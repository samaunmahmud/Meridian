package com.meridian.backend.service;

import tools.jackson.databind.ObjectMapper;
import com.meridian.backend.client.MarketDataProvider;
import com.meridian.backend.client.StockBar;
import com.meridian.backend.dto.AddTickerRequest;
import com.meridian.backend.dto.PricePointResponse;
import com.meridian.backend.dto.PriceUpdateMessage;
import com.meridian.backend.dto.TickerResponse;
import com.meridian.backend.dto.TickerSearchResult;
import com.meridian.backend.exception.InvalidRequestException;
import com.meridian.backend.exception.TickerNotFoundException;
import com.meridian.backend.model.AssetType;
import com.meridian.backend.model.DailyBar;
import com.meridian.backend.model.PriceHistory;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.repository.DailyBarRepository;
import com.meridian.backend.repository.PriceHistoryRepository;
import com.meridian.backend.repository.TickerRepository;
import com.meridian.backend.websocket.PriceWebSocketHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

@Service
public class MarketDataService {

    private static final Logger log = LoggerFactory.getLogger(MarketDataService.class);

    private final TickerRepository tickerRepository;
    private final PriceHistoryRepository priceHistoryRepository;
    private final MarketDataProvider marketDataProvider;
    private final PriceWebSocketHandler priceWebSocketHandler;
    private final ObjectMapper objectMapper;
    private final AlertService alertService;
    private final PendingOrderFiller pendingOrderFiller;
    private final Clock clock;
    private final MoversService moversService;
    private final DailyBarRepository dailyBarRepository;
    private final TradingMetrics metrics;

    // Price history: how much the chart endpoint returns at most when the caller does not say.
    static final int DEFAULT_MAX_POINTS = 2000;
    static final int MAX_POINTS_LIMIT = 5000;

    public MarketDataService(TickerRepository tickerRepository,
                              PriceHistoryRepository priceHistoryRepository,
                              MarketDataProvider marketDataProvider,
                              PriceWebSocketHandler priceWebSocketHandler,
                              ObjectMapper objectMapper,
                              AlertService alertService,
                              PendingOrderFiller pendingOrderFiller,
                              Clock clock,
                              MoversService moversService,
                              DailyBarRepository dailyBarRepository,
                              TradingMetrics metrics) {
        this.tickerRepository = tickerRepository;
        this.priceHistoryRepository = priceHistoryRepository;
        this.marketDataProvider = marketDataProvider;
        this.priceWebSocketHandler = priceWebSocketHandler;
        this.objectMapper = objectMapper;
        this.alertService = alertService;
        this.pendingOrderFiller = pendingOrderFiller;
        this.clock = clock;
        this.moversService = moversService;
        this.dailyBarRepository = dailyBarRepository;
        this.metrics = metrics;
    }

    /** The provider's class name, which is the one thing that identifies it without a new setting. */
    private String providerName() {
        return marketDataProvider.getClass().getSimpleName().replace("Provider", "").toLowerCase(java.util.Locale.ROOT);
    }

    public void pollAndStore(String symbol, String name, String exchange) {
        pollAndStore(symbol, name, exchange, AssetType.STOCK);
    }

    public void pollAndStore(String symbol, String name, String exchange, AssetType assetType) {
        Ticker ticker = tickerRepository.findBySymbol(symbol)
                .orElseGet(() -> tickerRepository.save(new Ticker(symbol, name, exchange, assetType)));

        BigDecimal price;
        if (ticker.getAssetType() == AssetType.CRYPTO) {
            price = fetchCryptoPrice(symbol);
        } else {
            // One provider call gives the price and the day's range together, so asking for the bar
            // costs nothing extra against the request budget. Providers that cannot give a bar
            // return null and the price is fetched on its own.
            StockBar bar = marketDataProvider.fetchDailyBar(symbol);
            price = bar == null ? fetchStockPrice(symbol) : bar.close();
            if (bar != null) {
                recordDailyBar(ticker, bar);
            }
        }

        if (price == null) {
            metrics.providerCall(providerName(), "no_data");
            return; // the provider already logged why there is no price
        }
        metrics.providerCall(providerName(), "ok");

        Instant recordedAt = Instant.now();
        PriceHistory priceHistory = new PriceHistory(ticker, price, recordedAt);
        priceHistoryRepository.save(priceHistory);

        log.info("Saved price for {}: {}", symbol, price);

        broadcastUpdate(symbol, price, recordedAt);
        alertService.checkAlertsForTicker(ticker, price);
        pendingOrderFiller.checkPendingOrders(ticker, price);
    }

    /**
     * Keeps one row per ticker per trading day. A day's figures are rewritten as the day goes on:
     * the high only rises and the low only falls, so an early poll's range is widened rather than
     * replaced, and a provider that reports no volume never erases a volume another poll recorded.
     */
    private void recordDailyBar(Ticker ticker, StockBar bar) {
        DailyBar existing = dailyBarRepository.findByTickerIdAndTradingDay(ticker.getId(), bar.tradingDay())
                .orElse(null);
        if (existing == null) {
            dailyBarRepository.save(new DailyBar(ticker, bar.tradingDay(), bar.high(), bar.low(), bar.close(),
                    bar.volume(), clock.instant()));
            return;
        }
        existing.setHigh(existing.getHigh().max(bar.high()));
        existing.setLow(existing.getLow().min(bar.low()));
        existing.setClosePrice(bar.close());
        if (bar.volume() != null) {
            existing.setVolume(bar.volume());
        }
        existing.setUpdatedAt(clock.instant());
        dailyBarRepository.save(existing);
    }

    // The provider returns null when it has no price for the symbol (it
    // logs why), and throws MarketDataUnavailableException when we can't ask.
    private BigDecimal fetchStockPrice(String symbol) {
        return marketDataProvider.fetchStockPrice(symbol);
    }

    private BigDecimal fetchCryptoPrice(String symbol) {
        return marketDataProvider.fetchCryptoPrice(symbol);
    }

    private void broadcastUpdate(String symbol, BigDecimal price, Instant recordedAt) {
        try {
            PriceUpdateMessage message = new PriceUpdateMessage("PRICE_UPDATE", symbol, price, recordedAt);
            String json = objectMapper.writeValueAsString(message);
            priceWebSocketHandler.broadcast(json);
        } catch (Exception e) {
            log.warn("Failed to broadcast price update for {}", symbol, e);
        }
    }

    public List<TickerResponse> getAllTickers() {
        return tickerRepository.findAll().stream()
                .map(t -> new TickerResponse(t.getSymbol(), t.getName(), t.getExchange(), t.getAssetType()))
                .toList();
    }

    // Real search against Alpha Vantage — lets a user find any actual stock
    // by company name or partial ticker (e.g. "apple" or "AAP") and get back
    // real matching symbols with their actual names — this is what makes
    // "add any stock" possible instead of a fixed list. Alpha Vantage's
    // SYMBOL_SEARCH only covers stocks/forex, so crypto tickers are added by
    // symbol directly instead of through search.
    public List<TickerSearchResult> searchTickers(String query) {
        if (query == null || query.isBlank()) {
            return Collections.emptyList();
        }
        return marketDataProvider.searchSymbols(query);
    }

    // Adds a new ticker to the tracked list and polls it once immediately,
    // so the user sees a real price right away instead of waiting up to a
    // full scheduler cycle for the first data point.
    public TickerResponse addTicker(AddTickerRequest request) {
        if (request.symbol() == null || request.symbol().isBlank()) {
            throw new InvalidRequestException("Symbol is required");
        }

        String symbol = request.symbol().toUpperCase();
        AssetType assetType = request.assetType() != null ? request.assetType() : AssetType.STOCK;
        boolean alreadyTracked = tickerRepository.findBySymbol(symbol).isPresent();

        pollAndStore(symbol, request.name(), request.exchange(), assetType);

        Ticker ticker = tickerRepository.findBySymbol(symbol)
                .orElseThrow(() -> new InvalidRequestException("Could not find price data for " + symbol));

        log.info("{} ticker: {}", alreadyTracked ? "Re-polled existing" : "Added new", symbol);
        return new TickerResponse(ticker.getSymbol(), ticker.getName(), ticker.getExchange(), ticker.getAssetType());
    }

    /**
     * Prices for a chart, newest first.
     *
     * @param range  "1D", "1W", "1M", "3M", "1Y" or "ALL" (also when null): only prices since then
     * @param points at most this many prices, spread evenly over the range (the newest and the oldest
     *               are always kept); null means {@value #DEFAULT_MAX_POINTS}
     * @param limit  just the newest N prices (for "what is it now"); overrides range and points
     */
    public List<PricePointResponse> getPriceHistory(String symbol, String range, Integer points, Integer limit) {
        Ticker ticker = tickerRepository.findBySymbol(symbol)
                .orElseThrow(() -> new TickerNotFoundException(symbol));

        if (limit != null) {
            if (limit < 1 || limit > MAX_POINTS_LIMIT) {
                throw new InvalidRequestException("limit must be between 1 and " + MAX_POINTS_LIMIT);
            }
            return priceHistoryRepository.findByTickerIdOrderByRecordedAtDesc(ticker.getId(), PageRequest.of(0, limit)).stream()
                    .map(p -> new PricePointResponse(p.getPrice(), p.getRecordedAt()))
                    .toList();
        }

        int maxPoints = points == null ? DEFAULT_MAX_POINTS : points;
        if (maxPoints < 2 || maxPoints > MAX_POINTS_LIMIT) {
            throw new InvalidRequestException("points must be between 2 and " + MAX_POINTS_LIMIT);
        }
        Duration window = windowFor(range);
        List<PriceHistory> rows;
        if (window == null) {
            rows = priceHistoryRepository.findByTickerIdOrderByRecordedAtDesc(ticker.getId());
        } else if (window.equals(ONE_DAY)) {
            rows = oneDay(ticker);
        } else {
            rows = priceHistoryRepository.findByTickerIdAndRecordedAtGreaterThanEqualOrderByRecordedAtDesc(
                    ticker.getId(), clock.instant().minus(window));
        }

        return Downsample.evenlyOverTime(rows, maxPoints, PriceHistory::getRecordedAt).stream()
                .map(p -> new PricePointResponse(p.getPrice(), p.getRecordedAt()))
                .toList();
    }

    private static final Duration ONE_DAY = Duration.ofDays(1);

    /**
     * The day up to the latest price, not up to now: on a weekend (or before the open) the last 24 hours
     * hold no stock prices, and the chart should show the last session instead. It starts with the price
     * the day's change is measured from (the previous close), so the chart's change is the day's change.
     */
    private List<PriceHistory> oneDay(Ticker ticker) {
        Optional<PriceHistory> newest = priceHistoryRepository.findFirstByTickerIdOrderByRecordedAtDesc(ticker.getId());
        if (newest.isEmpty()) return List.of();
        Instant from = moversService.referenceMoment(ticker.getAssetType(), newest.get().getRecordedAt());
        List<PriceHistory> rows = new ArrayList<>(
                priceHistoryRepository.findByTickerIdAndRecordedAtGreaterThanOrderByRecordedAtDesc(ticker.getId(), from));
        priceHistoryRepository.findFirstByTickerIdAndRecordedAtLessThanEqualOrderByRecordedAtDesc(ticker.getId(), from)
                .ifPresent(rows::add);
        return rows;
    }

    static Duration windowFor(String range) {
        if (range == null || range.isBlank() || range.equalsIgnoreCase("ALL")) return null;
        return switch (range.toUpperCase()) {
            case "1D" -> ONE_DAY;
            case "1W" -> Duration.ofDays(7);
            case "1M" -> Duration.ofDays(30);
            case "3M" -> Duration.ofDays(91);
            case "1Y" -> Duration.ofDays(365);
            default -> throw new InvalidRequestException("range must be one of 1D, 1W, 1M, 3M, 1Y, ALL");
        };
    }
}
