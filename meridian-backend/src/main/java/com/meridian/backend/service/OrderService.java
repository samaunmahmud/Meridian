package com.meridian.backend.service;

import com.meridian.backend.dto.OrderRequest;
import com.meridian.backend.dto.OrderResponse;
import com.meridian.backend.dto.ReplaceOrderRequest;
import com.meridian.backend.exception.InvalidOrderStateException;
import com.meridian.backend.exception.InvalidRequestException;
import com.meridian.backend.exception.OrderNotFoundException;
import com.meridian.backend.exception.TickerNotFoundException;
import com.meridian.backend.market.MarketCalendar;
import com.meridian.backend.model.Order;
import com.meridian.backend.model.OrderKind;
import com.meridian.backend.model.OrderStatus;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.model.Portfolio;
import com.meridian.backend.model.SupportedCurrency;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.model.User;
import com.meridian.backend.repository.OrderRepository;
import com.meridian.backend.repository.TickerRepository;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** What a user can do with orders: place, change, cancel, annotate and list them. Each method is one transaction. */
@Service
public class OrderService {

    private static final int MAX_NOTE_LENGTH = 500;

    private final PortfolioAccess portfolios;
    private final OrderRepository orderRepository;
    private final TickerRepository tickerRepository;
    private final MarketCalendar marketCalendar;
    private final TradePrices prices;
    private final OrderPlacement placement;
    private final OrderReservations reservations;
    private final TradingMetrics metrics;

    public OrderService(PortfolioAccess portfolios,
                        OrderRepository orderRepository,
                        TickerRepository tickerRepository,
                        MarketCalendar marketCalendar,
                        TradePrices prices,
                        OrderPlacement placement,
                        OrderReservations reservations,
                        TradingMetrics metrics) {
        this.portfolios = portfolios;
        this.orderRepository = orderRepository;
        this.tickerRepository = tickerRepository;
        this.marketCalendar = marketCalendar;
        this.prices = prices;
        this.placement = placement;
        this.reservations = reservations;
        this.metrics = metrics;
    }

    /**
     * Every order goes through here, so this is where the metrics are taken: how long placing an
     * order takes, and how each one ended. A refusal is counted by reason, because "refusals are
     * up" is only useful when it says whether the market is shut, the prices are stale or people
     * are simply running out of money.
     */
    @Transactional
    public OrderResponse placeOrder(OrderRequest request, User user) {
        Timer.Sample sample = metrics.startPlacement();
        try {
            OrderResponse response = place(request, user);
            metrics.placed(response.type(), response.kind(), response.status() == OrderStatus.FILLED);
            return response;
        } catch (RuntimeException refused) {
            metrics.refused(request.type(), request.kind() == null ? OrderKind.MARKET : request.kind(),
                    TradingMetrics.Rejection.of(refused));
            throw refused;
        } finally {
            metrics.endPlacement(sample);
        }
    }

    private OrderResponse place(OrderRequest request, User user) {
        if (request.quantity() == null || request.quantity().compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidRequestException("Quantity must be greater than zero");
        }
        Amounts.requireStorable(request.quantity(), "A quantity");

        Ticker ticker = tickerRepository.findBySymbol(request.symbol())
                .orElseThrow(() -> new TickerNotFoundException(request.symbol()));

        Portfolio portfolio = portfolios.lock(user);
        OrderKind kind = request.kind() == null ? OrderKind.MARKET : request.kind();
        BigDecimal quantity = request.quantity();

        SupportedCurrency settlement = request.settlementCurrency() == null ? SupportedCurrency.USD : request.settlementCurrency();
        Exits exits = new Exits(request.takeProfitPrice(), request.stopLossPrice());
        if (exits.any() && request.type() == OrderType.SELL) {
            return placement.placeSellPair(portfolio, ticker, kind, quantity, request.limitPrice(), request.stopPrice(), exits, settlement);
        }
        if (exits.any()) {
            exits.requireAround(kind == OrderKind.LIMIT ? request.limitPrice() : prices.current(ticker));
        }

        return switch (kind) {
            // While a stock market is closed a market order is queued and fills at the open.
            case MARKET -> marketCalendar.isOpen(ticker.getAssetType())
                    ? placement.placeMarketOrder(portfolio, ticker, request.type(), quantity, settlement, exits)
                    : placement.placePendingOrder(portfolio, ticker, request.type(), OrderKind.MARKET, quantity, null, null, null, settlement, exits);
            case LIMIT -> placement.placePendingOrder(portfolio, ticker, request.type(), OrderKind.LIMIT, quantity, request.limitPrice(), null, null, settlement, exits);
            case STOP_LOSS -> placement.placePendingOrder(portfolio, ticker, request.type(), OrderKind.STOP_LOSS, quantity, null, request.stopPrice(), null, settlement, Exits.NONE);
            case TRAILING_STOP -> placement.placeTrailingStop(portfolio, ticker, request.type(), quantity, request.trailPercent(), settlement);
        };
    }

    @Transactional
    public void cancelOrder(Long orderId, User user) {
        Portfolio portfolio = portfolios.lock(user);
        Order order = orderRepository.findByIdAndPortfolioId(orderId, portfolio.getId())
                .orElseThrow(() -> new OrderNotFoundException(orderId));

        if (order.getStatus() != OrderStatus.PENDING) {
            throw new InvalidOrderStateException("Only pending orders can be cancelled");
        }

        reservations.release(order);
        order.setStatus(OrderStatus.CANCELLED);
        order.setCancelledAt(Instant.now());
        orderRepository.save(order);
        placement.cancelLinked(order); // to keep one half, place it again on its own
    }

    // Changes a pending order's quantity and price by cancelling it and placing
    // a new one with the same symbol, side, kind and wallet, all in one
    // transaction: if the new order can't be placed (not enough cash or
    // shares), everything rolls back and the original order is untouched.
    // A queued market order has nothing to change but its quantity, so it is
    // not editable: cancel it instead.
    @Transactional
    public OrderResponse replaceOrder(Long orderId, ReplaceOrderRequest request, User user) {
        Portfolio portfolio = portfolios.lock(user);
        Order old = orderRepository.findByIdAndPortfolioId(orderId, portfolio.getId())
                .orElseThrow(() -> new OrderNotFoundException(orderId));
        if (old.getStatus() != OrderStatus.PENDING) {
            throw new InvalidOrderStateException("Only pending orders can be changed");
        }
        if (old.getKind() == OrderKind.MARKET) {
            throw new InvalidOrderStateException("A queued market order can't be changed; cancel it and place a new one");
        }
        if (request.quantity() == null || request.quantity().signum() <= 0) {
            throw new InvalidRequestException("Quantity must be greater than zero");
        }
        Amounts.requireStorable(request.quantity(), "A quantity");

        reservations.release(old);
        old.setStatus(OrderStatus.CANCELLED);
        old.setCancelledAt(Instant.now());
        orderRepository.save(old);

        Ticker ticker = old.getTicker();
        SupportedCurrency settlement = TradeExecutor.settlementOf(old);
        if (old.getLinkedOrderId() != null) {
            // Both halves are replaced: the other one keeps its price and follows the new quantity.
            Order other = orderRepository.findById(old.getLinkedOrderId()).orElseThrow();
            placement.cancelLinked(old);
            boolean takeProfit = old.getKind() == OrderKind.LIMIT;
            OrderPlacement.ExitPair pair = placement.openPair(portfolio, ticker, request.quantity(), takeProfit
                    ? new Exits(request.limitPrice(), other.getStopPrice())
                    : new Exits(other.getLimitPrice(), request.stopPrice()), settlement);
            return OrderResponses.of(takeProfit ? pair.takeProfit() : pair.stopLoss(), null);
        }
        Exits exits = new Exits(old.getTakeProfitPrice(), old.getStopLossPrice());
        if (exits.any()) {
            exits.requireAround(request.limitPrice());
        }
        return switch (old.getKind()) {
            case LIMIT -> placement.placePendingOrder(portfolio, ticker, old.getType(), OrderKind.LIMIT, request.quantity(),
                    request.limitPrice(), null, null, settlement, exits);
            case STOP_LOSS -> placement.placePendingOrder(portfolio, ticker, old.getType(), OrderKind.STOP_LOSS, request.quantity(),
                    null, request.stopPrice(), null, settlement, Exits.NONE);
            case TRAILING_STOP -> placement.placeTrailingStop(portfolio, ticker, old.getType(), request.quantity(),
                    request.trailPercent(), settlement);
            case MARKET -> throw new IllegalStateException("unreachable");
        };
    }

    /** Sets or (with a blank note) clears the note on one of the user's orders, in any status. */
    @Transactional
    public OrderResponse setNote(Long orderId, String note, User user) {
        Portfolio portfolio = portfolios.getOrCreate(user);
        Order order = orderRepository.findByIdAndPortfolioId(orderId, portfolio.getId())
                .orElseThrow(() -> new OrderNotFoundException(orderId));
        String trimmed = note == null ? "" : note.strip();
        if (trimmed.length() > MAX_NOTE_LENGTH) {
            throw new InvalidRequestException("A note can be at most " + MAX_NOTE_LENGTH + " characters");
        }
        order.setNote(trimmed.isEmpty() ? null : trimmed);
        Map<Long, BigDecimal> realized = PnlReplay.realizedByOrder(
                orderRepository.findByPortfolioIdOrderByCreatedAtDesc(portfolio.getId()));
        return OrderResponses.of(orderRepository.save(order), realized.get(order.getId()));
    }

    // Sells carry the gain or loss they realized (worked out by replaying the history, see PnlReplay).
    // Reads each order's ticker, so it needs a session outside a web request too.
    @Transactional
    public List<OrderResponse> getOrderHistory(User user) {
        Portfolio portfolio = portfolios.getOrCreate(user);
        List<Order> orders = orderRepository.findByPortfolioIdOrderByCreatedAtDesc(portfolio.getId());
        Map<Long, BigDecimal> realized = PnlReplay.realizedByOrder(orders);
        return orders.stream()
                .map(o -> OrderResponses.of(o, realized.get(o.getId())))
                .toList();
    }

    @Transactional
    public List<OrderResponse> getOpenOrders(User user) {
        Portfolio portfolio = portfolios.getOrCreate(user);
        return orderRepository.findByPortfolioIdAndStatusOrderByCreatedAtDesc(portfolio.getId(), OrderStatus.PENDING).stream()
                .map(o -> OrderResponses.of(o, null))
                .toList();
    }
}
