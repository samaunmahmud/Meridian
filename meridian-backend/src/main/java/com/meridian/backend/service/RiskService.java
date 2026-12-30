package com.meridian.backend.service;

import com.meridian.backend.dto.HoldingResponse;
import com.meridian.backend.dto.PortfolioResponse;
import com.meridian.backend.dto.RiskResponse;
import com.meridian.backend.dto.RiskResponse.Benchmark;
import com.meridian.backend.dto.RiskResponse.Check;
import com.meridian.backend.dto.RiskResponse.CheckId;
import com.meridian.backend.dto.RiskResponse.Verdict;
import com.meridian.backend.dto.ConcentrationResponse;
import com.meridian.backend.dto.RiskResponse.Drawdown;
import com.meridian.backend.dto.RiskResponse.Estimate;
import com.meridian.backend.dto.RiskResponse.Point;
import com.meridian.backend.dto.RiskResponse.Spread;
import com.meridian.backend.dto.RiskResponse.Tail;
import com.meridian.backend.exception.TickerNotFoundException;
import com.meridian.backend.market.MarketCalendar;
import com.meridian.backend.model.AssetType;
import com.meridian.backend.model.Order;
import com.meridian.backend.model.OrderStatus;
import com.meridian.backend.model.PriceHistory;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.model.User;
import com.meridian.backend.repository.OrderRepository;
import com.meridian.backend.repository.PortfolioRepository;
import com.meridian.backend.repository.PriceHistoryRepository;
import com.meridian.backend.repository.TickerRepository;
import com.meridian.backend.service.BenchmarkService.GrowthHistory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Volatility, drawdown, Sharpe, Sortino and beta from the recorded value history, plus checks on how today's money
 * is spread. All of it runs on time-weighted growth (see {@link TimeWeightedReturn}), so a withdrawal is not a crash.
 */
@Service
public class RiskService {

    /** About a month of trading. Yearly figures from a few days swing wildly, so they are not shown at all. */
    public static final int MIN_DAILY_RETURNS = 20;
    /**
     * Expected Shortfall averages the worst {@code floor(n * 2.5%)} days, so below 40 days there is no tail to
     * average: the figure would be one day, which is a fact about that day and not about the portfolio.
     */
    public static final int MIN_TAIL_RETURNS = 40;
    /** Each tail forecast in the backtest is based on this many past days, the usual length for a daily VaR window. */
    public static final int TAIL_WINDOW = 250;
    /** And it is only reported once this many days have been forecast and checked; fewer settles nothing. */
    public static final int MIN_BACKTEST_DAYS = 60;
    // Rules of thumb, not advice: the report shows each limit next to the value it was compared with.
    public static final BigDecimal MAX_SINGLE_HOLDING = new BigDecimal("25");
    public static final BigDecimal MIN_EFFECTIVE_HOLDINGS = new BigDecimal("5");
    public static final BigDecimal MAX_CRYPTO = new BigDecimal("20");
    public static final BigDecimal MAX_FEES = new BigDecimal("1");
    private static final int CHART_POINTS = 300;
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private final BenchmarkService benchmarkService;
    private final ConcentrationService concentrationService;
    private final PortfolioService portfolioService;
    private final PortfolioRepository portfolioRepository;
    private final TickerRepository tickerRepository;
    private final PriceHistoryRepository priceHistoryRepository;
    private final OrderRepository orderRepository;
    private final MarketCalendar marketCalendar;
    private final Clock clock;
    private final BigDecimal riskFreePercent;

    public RiskService(BenchmarkService benchmarkService, PortfolioService portfolioService,
                       PortfolioRepository portfolioRepository, TickerRepository tickerRepository,
                       PriceHistoryRepository priceHistoryRepository,
                       OrderRepository orderRepository, MarketCalendar marketCalendar, Clock clock,
                       ConcentrationService concentrationService,
                       @Value("${risk.free-rate-percent:0}") BigDecimal riskFreePercent) {
        this.benchmarkService = benchmarkService;
        this.concentrationService = concentrationService;
        this.portfolioService = portfolioService;
        this.portfolioRepository = portfolioRepository;
        this.tickerRepository = tickerRepository;
        this.priceHistoryRepository = priceHistoryRepository;
        this.orderRepository = orderRepository;
        this.marketCalendar = marketCalendar;
        this.clock = clock;
        this.riskFreePercent = riskFreePercent;
    }

    /**
     * @param symbol the ticker to measure beta against, or null for none
     * @param range  "1D", "1W", "1M", "3M", "1Y" or "ALL" (also when null)
     */
    @Transactional
    public RiskResponse report(User user, String symbol, String range) {
        Duration window = MarketDataService.windowFor(range);
        Ticker ticker = symbol == null || symbol.isBlank() ? null
                : tickerRepository.findBySymbol(symbol.trim().toUpperCase()).orElseThrow(() -> new TickerNotFoundException(symbol));
        PortfolioResponse valuation = portfolioService.getPortfolioValuation(user); // also creates a missing portfolio

        GrowthHistory history = benchmarkService.growthHistory(user)
                .since(window == null ? null : clock.instant().minus(window));
        List<Instant> times = history.times();
        double[] growth = history.growth();

        List<Integer> closes = dayCloses(times);
        double[] daily = dailyReturns(times, growth, closes);
        boolean enough = daily.length >= MIN_DAILY_RETURNS;
        double riskFree = riskFreePercent.doubleValue() / 100;

        return new RiskResponse(daily.length, MIN_DAILY_RETURNS,
                enough ? percent(RiskMath.annualVolatility(daily)) : null,
                enough ? round(RiskMath.sharpe(daily, riskFree)) : null,
                enough ? round(RiskMath.sortino(daily, riskFree)) : null,
                riskFreePercent,
                drawdown(times, growth),
                ticker == null ? null : benchmark(ticker, times, growth, closes),
                tail(daily),
                checks(user, valuation),
                spread(valuation));
    }

    /**
     * What the worst 2.5% of days cost, from the days themselves and from a bell curve over the same days, with the
     * three published tests of whether the figure survives days it had not seen. Null until there are enough days.
     */
    private static Tail tail(double[] daily) {
        double level = TailRisk.BASEL_TAIL;
        BigDecimal levelPercent = BigDecimal.valueOf(level).multiply(HUNDRED).stripTrailingZeros();
        if (daily.length < MIN_TAIL_RETURNS) {
            return new Tail(levelPercent, daily.length, MIN_TAIL_RETURNS, null, null, null, null,
                    TAIL_WINDOW + MIN_BACKTEST_DAYS);
        }
        TailRisk.Estimate observed = TailRisk.historical(daily, level);
        TailRisk.Estimate normal = TailRisk.gaussian(daily, level);
        if (observed == null) {
            return new Tail(levelPercent, daily.length, MIN_TAIL_RETURNS, null, null, null, null,
                    TAIL_WINDOW + MIN_BACKTEST_DAYS);
        }
        TailRisk.Backtest backtest = daily.length >= TAIL_WINDOW + MIN_BACKTEST_DAYS
                ? TailRisk.backtest(daily, level, TAIL_WINDOW) : null;
        return new Tail(levelPercent, daily.length, MIN_TAIL_RETURNS,
                estimate(observed), estimate(normal),
                percent(TailRisk.scaleOverDays(observed.expectedShortfall(), 10)),
                backtest == null ? null : new RiskResponse.Backtest(
                        backtest.days(), backtest.breaches(), round(backtest.expectedBreaches()), TAIL_WINDOW,
                        round(backtest.kupiecLr()), !backtest.countRejected(),
                        round(backtest.independenceLr()), !backtest.clusteringRejected(),
                        backtest.esZ2() == null ? null : round(backtest.esZ2()), !backtest.shortfallRejected()),
                TAIL_WINDOW + MIN_BACKTEST_DAYS);
    }

    private static Estimate estimate(TailRisk.Estimate e) {
        return e == null ? null : new Estimate(percent(e.valueAtRisk()), percent(e.expectedShortfall()));
    }

    private static Drawdown drawdown(List<Instant> times, double[] growth) {
        RiskMath.Drawdown d = RiskMath.drawdown(times, growth);
        if (d == null) return null;
        List<Point> all = new ArrayList<>(times.size());
        for (int i = 0; i < times.size(); i++) all.add(new Point(times.get(i), round(d.series()[i])));
        List<Point> points = new ArrayList<>(Downsample.evenlyOverTime(all, CHART_POINTS, Point::at));
        // Thinning can skip the very moment the headline figure is about.
        if (d.troughAt() != null && points.stream().noneMatch(p -> p.at().equals(d.troughAt()))) {
            points.add(new Point(d.troughAt(), round(d.maxPercent())));
            points.sort(Comparator.comparing(Point::at));
        }
        return new Drawdown(round(d.maxPercent()), d.peakAt(), d.troughAt(), d.recoveredAt(), round(d.currentPercent()), points);
    }

    /**
     * The last recorded value of each finished trading day, as positions in {@code times}. Weekends and holidays have
     * no close of their own (stocks don't move, and counting them would water the volatility down); what crypto does
     * then shows up in the next trading day. Today is left out: it isn't over.
     */
    private List<Integer> dayCloses(List<Instant> times) {
        LocalDate today = marketCalendar.dayOf(clock.instant());
        Map<LocalDate, Integer> lastOfDay = new TreeMap<>();
        for (int i = 0; i < times.size(); i++) {
            LocalDate day = marketCalendar.dayOf(times.get(i));
            if (day.isBefore(today) && marketCalendar.isTradingDay(day)) lastOfDay.put(day, i);
        }
        return List.copyOf(lastOfDay.values());
    }

    private double[] dailyReturns(List<Instant> times, double[] growth, List<Integer> closes) {
        List<Double> returns = new ArrayList<>();
        for (int c = 1; c < closes.size(); c++) {
            int from = closes.get(c - 1);
            int to = closes.get(c);
            if (consecutive(times.get(from), times.get(to)) && growth[from] > 0) returns.add(growth[to] / growth[from] - 1);
        }
        return toArray(returns);
    }

    // If the server was off for days, the move across the gap is not one day's return.
    private boolean consecutive(Instant from, Instant to) {
        return marketCalendar.nextTradingDay(marketCalendar.dayOf(from)).equals(marketCalendar.dayOf(to));
    }

    // Both sides are read at the same moments, so a day only counts when both have a value at each end of it.
    private Benchmark benchmark(Ticker ticker, List<Instant> times, double[] growth, List<Integer> closes) {
        List<Double> mine = new ArrayList<>();
        List<Double> theirs = new ArrayList<>();
        if (closes.size() >= 2) {
            List<PriceHistory> prices = benchmarkService.pricesFrom(ticker.getId(), times.get(closes.get(0)));
            double[] priceAt = new double[closes.size()]; // 0 = no price yet
            int p = -1;
            for (int c = 0; c < closes.size(); c++) {
                Instant at = times.get(closes.get(c));
                while (p + 1 < prices.size() && !prices.get(p + 1).getRecordedAt().isAfter(at)) p++;
                if (p >= 0) priceAt[c] = prices.get(p).getPrice().doubleValue();
            }
            for (int c = 1; c < closes.size(); c++) {
                int from = closes.get(c - 1);
                int to = closes.get(c);
                if (priceAt[c - 1] <= 0 || growth[from] <= 0 || !consecutive(times.get(from), times.get(to))) continue;
                mine.add(growth[to] / growth[from] - 1);
                theirs.add(priceAt[c] / priceAt[c - 1] - 1);
            }
        }
        boolean enough = mine.size() >= MIN_DAILY_RETURNS;
        return new Benchmark(ticker.getSymbol(), ticker.getName(),
                enough ? round(RiskMath.beta(toArray(mine), toArray(theirs))) : null,
                enough ? percent(RiskMath.annualVolatility(toArray(theirs))) : null);
    }

    /**
     * How spread out the holdings really are, from how they move rather than from how many there
     * are. The existing SPREAD check counts holdings by weight, which says five evenly split
     * positions are five bets even when all five are the same bet in different clothes.
     *
     * <p>Null, rather than an empty shape, when fewer than two holdings have enough price history:
     * there is nothing to say about how one thing moves with itself.
     */
    private Spread spread(PortfolioResponse valuation) {
        BigDecimal held = valuation.holdingsValue();
        if (held == null || held.signum() <= 0 || valuation.holdings().size() < 2) {
            return null;
        }
        List<Diversification.Holding> holdings = new ArrayList<>();
        for (HoldingResponse holding : valuation.holdings()) {
            Long tickerId = tickerRepository.findBySymbol(holding.symbol()).map(Ticker::getId).orElse(null);
            List<Double> closes = tickerId == null ? List.of() : dailyCloses(tickerId);
            holdings.add(new Diversification.Holding(holding.symbol(),
                    holding.marketValue().divide(held, 8, RoundingMode.HALF_UP).doubleValue(), closes));
        }
        Diversification.Spread worked = Diversification.of(holdings);
        if (worked == null) {
            return null;
        }
        return new Spread(worked.ratio(), worked.independentBets(), worked.holdingsCounted(),
                worked.portfolioVol(), worked.averageVol(), worked.averageCorrelation(),
                worked.closestPair() == null ? null
                        : new RiskResponse.Pair(worked.closestPair().a(), worked.closestPair().b(),
                                worked.closestPair().correlation()),
                worked.skipped(), worked.summary());
    }

    /**
     * One close a trading day for a ticker, oldest first. The price feed records many points a day,
     * so the last of each day is taken: a correlation worked out from intraday ticks would measure
     * when the provider was polled as much as how the price moved.
     */
    private List<Double> dailyCloses(Long tickerId) {
        Map<LocalDate, BigDecimal> lastOfDay = new TreeMap<>();
        for (PriceHistory point : priceHistoryRepository.findByTickerIdOrderByRecordedAtDesc(tickerId)) {
            lastOfDay.putIfAbsent(marketCalendar.dayOf(point.getRecordedAt()), point.getPrice());
        }
        return lastOfDay.values().stream().map(BigDecimal::doubleValue).toList();
    }

    private List<Check> checks(User user, PortfolioResponse valuation) {
        List<HoldingResponse> held = valuation.holdings().stream().filter(h -> h.marketValue().signum() > 0).toList();
        if (held.isEmpty()) return List.of();
        List<Check> checks = new ArrayList<>();

        // Both of these are about how concentrated the money is, so both have to look through any
        // fund held. Counting an index fund as one position told a holder that the most diversified
        // thing they owned was their biggest concentration risk, and that their money was spread
        // across fewer companies than it really was -- wrong in opposite directions in the same panel.
        ConcentrationResponse look = concentrationService.look(user);
        checks.add(largestCompany(held, valuation, look));
        checks.add(spread(held, look));

        BigDecimal crypto = held.stream().filter(h -> isCrypto(h.symbol())).map(HoldingResponse::marketValue)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        checks.add(atMost(CheckId.CRYPTO, share(crypto, valuation.totalValue()), MAX_CRYPTO, null));

        BigDecimal putIn = benchmarkService.amountPutIn(user);
        if (putIn.signum() > 0) checks.add(atMost(CheckId.FEES, share(feesPaid(user), putIn), MAX_FEES, null));
        return checks;
    }

    /**
     * The largest single company, once funds are opened up.
     *
     * <p>The share is a floor: money inside a fund nobody has loaded constituents for could hold
     * more of the same company. So a floor past the limit is a real failure, and a floor under it
     * is only a pass when even the unseen money landing entirely on that company would keep it
     * under. Between the two there is no answer, and the check says so.
     */
    private Check largestCompany(List<HoldingResponse> held, PortfolioResponse valuation,
                                 ConcentrationResponse look) {
        if (look.exposures().isEmpty()) {
            // Nothing could be seen through at all -- every holding is a fund with no constituents.
            HoldingResponse largest = held.stream().max(Comparator.comparing(HoldingResponse::marketValue))
                    .orElseThrow();
            return new Check(CheckId.LARGEST_HOLDING, Verdict.UNKNOWN,
                    share(largest.marketValue(), valuation.totalValue()), MAX_SINGLE_HOLDING, largest.symbol(),
                    "Every holding is a fund whose contents are not loaded, so there is nothing to look through.");
        }
        ConcentrationResponse.Exposure biggest = look.exposures().get(0);
        // The look-through measures shares of the invested money, deliberately leaving cash out:
        // cash is not a bet on anything and counting it would flatter every weight. This check
        // has always measured against the whole portfolio, cash included, and its 25% limit is
        // calibrated to that. Rescaling keeps the denominator where it was, so this change does
        // one thing -- count companies instead of positions -- rather than quietly also moving
        // the line, which would fail people whose only change was holding more cash.
        BigDecimal floor = ofWholePortfolio(biggest.share(), look, valuation);
        BigDecimal ceiling = floor.add(ofWholePortfolio(look.unattributed(), look, valuation));
        if (floor.compareTo(MAX_SINGLE_HOLDING) > 0) {
            return new Check(CheckId.LARGEST_HOLDING, Verdict.FAILED, floor, MAX_SINGLE_HOLDING, biggest.symbol());
        }
        if (ceiling.compareTo(MAX_SINGLE_HOLDING) <= 0) {
            return new Check(CheckId.LARGEST_HOLDING, Verdict.PASSED, floor, MAX_SINGLE_HOLDING, biggest.symbol());
        }
        return new Check(CheckId.LARGEST_HOLDING, Verdict.UNKNOWN, floor, MAX_SINGLE_HOLDING, biggest.symbol(),
                look.unattributed().toPlainString() + "% of the money is inside funds whose contents are not "
                        + "loaded, so this could be as much as " + ceiling.toPlainString() + "%.");
    }

    /** A share of the invested money, restated as a share of the whole portfolio. */
    private static BigDecimal ofWholePortfolio(BigDecimal share, ConcentrationResponse look,
                                               PortfolioResponse valuation) {
        BigDecimal total = valuation.totalValue();
        if (total.signum() <= 0 || look.invested().signum() <= 0) {
            return share;
        }
        return share.multiply(look.invested()).divide(total, 2, RoundingMode.HALF_UP);
    }

    /**
     * How many separate companies the money behaves like, as an interval.
     *
     * <p>A pass needs the worst case to clear the limit and a failure needs the best case to miss
     * it; an interval straddling the limit is an honest "cannot tell".
     */
    private Check spread(List<HoldingResponse> held, ConcentrationResponse look) {
        if (look.positions() == 0) {
            return new Check(CheckId.SPREAD, Verdict.UNKNOWN, BigDecimal.ZERO, MIN_EFFECTIVE_HOLDINGS, null,
                    "Nothing is held.");
        }
        // One decimal, as this check has always reported and as the concentration panel prints:
        // the second place is meaningless on a figure whose range is often several whole
        // companies wide, and quoting it would read as precision that is not there.
        BigDecimal worst = look.holdsAtLeast().setScale(1, RoundingMode.HALF_UP);
        BigDecimal best = look.holdsAtMost().setScale(1, RoundingMode.HALF_UP);
        if (worst.compareTo(MIN_EFFECTIVE_HOLDINGS) >= 0) {
            return new Check(CheckId.SPREAD, Verdict.PASSED, worst, MIN_EFFECTIVE_HOLDINGS, null);
        }
        if (best.compareTo(MIN_EFFECTIVE_HOLDINGS) < 0) {
            return new Check(CheckId.SPREAD, Verdict.FAILED, best, MIN_EFFECTIVE_HOLDINGS, null);
        }
        return new Check(CheckId.SPREAD, Verdict.UNKNOWN, worst, MIN_EFFECTIVE_HOLDINGS, null,
                "Somewhere between " + worst.toPlainString() + " and " + best.toPlainString()
                        + " companies, because the contents of a fund held are not loaded.");
    }

    private boolean isCrypto(String symbol) {
        return tickerRepository.findBySymbol(symbol).map(t -> t.getAssetType() == AssetType.CRYPTO).orElse(false);
    }

    private BigDecimal feesPaid(User user) {
        Long portfolioId = portfolioRepository.findByUserId(user.getId()).orElseThrow().getId();
        return orderRepository.findByPortfolioIdAndStatusOrderByCreatedAtDesc(portfolioId, OrderStatus.FILLED).stream()
                .map(Order::getFeeAmount).filter(fee -> fee != null).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static Check atMost(CheckId id, BigDecimal value, BigDecimal limit, String symbol) {
        return new Check(id, value.compareTo(limit) <= 0 ? Verdict.PASSED : Verdict.FAILED, value, limit, symbol);
    }

    private static BigDecimal share(BigDecimal part, BigDecimal total) {
        return total.signum() <= 0 ? BigDecimal.ZERO : part.multiply(HUNDRED).divide(total, 2, RoundingMode.HALF_UP);
    }

    private static double[] toArray(List<Double> values) {
        return values.stream().mapToDouble(Double::doubleValue).toArray();
    }

    private static BigDecimal percent(Double fraction) {
        return fraction == null ? null : round(fraction * 100);
    }

    private static BigDecimal round(Double value) {
        return value == null ? null : BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
    }
}
