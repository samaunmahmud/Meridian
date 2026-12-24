package com.meridian.backend.service;

import com.meridian.backend.dto.OrderFilledMessage;
import com.meridian.backend.dto.OrderRejectedMessage;
import com.meridian.backend.exception.InsufficientFundsException;
import com.meridian.backend.exception.InsufficientSharesException;
import com.meridian.backend.exception.InvalidRequestException;
import com.meridian.backend.mail.EmailNotifier;
import com.meridian.backend.market.MarketCalendar;
import com.meridian.backend.model.Order;
import com.meridian.backend.model.OrderKind;
import com.meridian.backend.model.OrderStatus;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.model.Portfolio;
import com.meridian.backend.model.SupportedCurrency;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.repository.OrderRepository;
import com.meridian.backend.repository.PortfolioRepository;
import com.meridian.backend.websocket.PriceWebSocketHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;

/** Watches waiting orders: fills them when the price reaches their terms, or rejects them, and tells the user. */
@Service
public class PendingOrderFiller {

    private static final Logger log = LoggerFactory.getLogger(PendingOrderFiller.class);

    private final PortfolioRepository portfolioRepository;
    private final OrderRepository orderRepository;
    private final MarketCalendar marketCalendar;
    private final OrderReservations reservations;
    private final ExecutionModel executionModel;
    private final TradingMetrics metrics;
    private final TradeExecutor executor;
    private final OrderPlacement placement;
    private final PriceWebSocketHandler priceWebSocketHandler;
    private final ObjectMapper objectMapper;
    private final EmailNotifier emailNotifier;
    private final String publicUrl;
    // Runs one pending-order fill in its own transaction, so a failure on one
    // order can never roll back (and block) the fills of other orders.
    private final TransactionTemplate perOrderTransaction;

    public PendingOrderFiller(PortfolioRepository portfolioRepository,
                              OrderRepository orderRepository,
                              MarketCalendar marketCalendar,
                              OrderReservations reservations,
                              ExecutionModel executionModel,
                              TradingMetrics metrics,
                              TradeExecutor executor,
                              OrderPlacement placement,
                              PriceWebSocketHandler priceWebSocketHandler,
                              ObjectMapper objectMapper,
                              EmailNotifier emailNotifier,
                              @Value("${app.public-url:http://localhost}") String publicUrl,
                              PlatformTransactionManager transactionManager) {
        this.portfolioRepository = portfolioRepository;
        this.orderRepository = orderRepository;
        this.marketCalendar = marketCalendar;
        this.reservations = reservations;
        this.executionModel = executionModel;
        this.metrics = metrics;
        this.executor = executor;
        this.placement = placement;
        this.priceWebSocketHandler = priceWebSocketHandler;
        this.objectMapper = objectMapper;
        this.emailNotifier = emailNotifier;
        this.publicUrl = publicUrl.endsWith("/") ? publicUrl.substring(0, publicUrl.length() - 1) : publicUrl;
        this.perOrderTransaction = new TransactionTemplate(transactionManager);
        this.perOrderTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // Called every time a fresh price is recorded for a ticker. Fills any
    // PENDING order whose condition the new price satisfies, at that price —
    // by the time this condition is true, currentPrice is already at least
    // as good for the trader as the limit/stop they asked for.
    //
    // Deliberately NOT one big transaction: each order is filled in its own
    // transaction, so one order that can't fill (or a failure on one user)
    // never rolls back or blocks everyone else's fills for that ticker.
    public void checkPendingOrders(Ticker ticker, BigDecimal currentPrice) {
        // Outside the trading session the provider just repeats the last close: nothing fills on it.
        if (!marketCalendar.isOpen(ticker.getAssetType())) {
            return;
        }
        List<Long> pendingIds = orderRepository.findIdsByTickerIdAndStatus(ticker.getId(), OrderStatus.PENDING);

        for (Long orderId : pendingIds) {
            try {
                UserNotice notice = perOrderTransaction.execute(tx -> tryFill(orderId, currentPrice));
                if (notice != null) {
                    sendToUser(notice);
                }
            } catch (InsufficientFundsException | InsufficientSharesException | InvalidRequestException e) {
                // A permanent problem (the order can no longer be paid for):
                // reject it and free what it reserved, instead of retrying
                // it on every price tick forever.
                log.warn("Rejecting pending order {}: {}", orderId, e.getMessage());
                rejectOrder(orderId, e.getMessage());
                metrics.pendingResolved(OrderKind.MARKET, "refused_" + TradingMetrics.Rejection.of(e).name()
                        .toLowerCase(java.util.Locale.ROOT));
            } catch (RuntimeException e) {
                log.warn("Pending order {} could not be filled; will retry on the next price update", orderId, e);
            }
        }
    }

    private UserNotice tryFill(Long orderId, BigDecimal currentPrice) {
        Long portfolioId = orderRepository.findPortfolioIdById(orderId).orElse(null);
        if (portfolioId == null) return null;

        // Lock first, THEN read the order: a cancel or another fill may have
        // changed it since the scheduler listed it as PENDING.
        portfolioRepository.findByIdForUpdate(portfolioId).orElseThrow();
        Order order = orderRepository.findById(orderId).orElse(null);
        if (order == null || order.getStatus() != OrderStatus.PENDING) return null;

        boolean shouldFill = switch (order.getKind()) {
            case LIMIT -> order.getType() == OrderType.BUY
                    ? currentPrice.compareTo(order.getLimitPrice()) <= 0
                    : currentPrice.compareTo(order.getLimitPrice()) >= 0;
            case STOP_LOSS, TRAILING_STOP -> currentPrice.compareTo(order.getStopPrice()) <= 0;
            case MARKET -> true; // queued while the market was closed: fills at the first price after the open
        };
        if (!shouldFill) {
            // A new high pulls a trailing stop up behind it; it never moves down.
            if (order.getKind() == OrderKind.TRAILING_STOP) {
                BigDecimal raised = OrderPlacement.trailingStopFor(currentPrice, order.getTrailPercent());
                if (raised.compareTo(order.getStopPrice()) > 0) {
                    order.setStopPrice(raised);
                    orderRepository.save(order);
                }
            }
            return null;
        }

        // A limit order rests in the book at its own price, so it pays no spread. A stop, once it
        // triggers, is a market order and pays what one costs — which is the whole point of the
        // warning that a stop does not guarantee the stop price.
        BigDecimal fillPrice = currentPrice;
        if (order.getKind() != OrderKind.LIMIT) {
            ExecutionCosts.Cost cost = executionModel.costOf(order.getTicker(), order.getType(),
                    order.getQuantity(), currentPrice);
            fillPrice = cost.fillPrice();
            order.setExecutionCost(cost.referencePrice(), cost.spreadCost(), cost.impactCost());
        }
        fillPendingOrder(order, fillPrice);
        metrics.pendingResolved(order.getKind(), "filled");
        String kindWords = switch (order.getKind()) {
            case MARKET -> "queued market order";
            case LIMIT -> "limit order";
            case STOP_LOSS -> "stop-loss order";
            case TRAILING_STOP -> "trailing stop order";
        };
        String price = order.getPrice().setScale(2, RoundingMode.HALF_UP).toPlainString();
        String next = order.getLinkedOrderId() != null
                ? "The " + (order.getKind() == OrderKind.LIMIT ? "stop-loss" : "take-profit") + " linked to it was cancelled.\n\n"
                : order.getTakeProfitPrice() != null || order.getStopLossPrice() != null
                ? "The exits you set for these shares are now in place.\n\n" : "";
        return new UserNotice(order.getPortfolio().getUser().getId(), new OrderFilledMessage(
                "ORDER_FILLED", order.getId(), order.getTicker().getSymbol(),
                order.getType(), order.getQuantity(), order.getPrice(), order.getExecutedAt()),
                confirmedEmailOf(order),
                "Order filled: " + describeOrder(order) + " @ $" + price,
                "Your " + kindWords + " to " + describeOrder(order) + " was filled at $" + price + ".\n\n" + next
                        + "See it in Meridian: " + publicUrl);
    }

    private void fillPendingOrder(Order order, BigDecimal fillPrice) {
        reservations.release(order);

        Portfolio portfolio = order.getPortfolio();
        Ticker ticker = order.getTicker();

        // Settles in the wallet chosen when the order was placed.
        SupportedCurrency settlement = TradeExecutor.settlementOf(order);
        TradeExecutor.TradeExecution execution = order.getType() == OrderType.BUY
                ? executor.buy(portfolio, ticker, order.getQuantity(), fillPrice, order.getId(), settlement)
                : executor.sell(portfolio, ticker, order.getQuantity(), fillPrice, order.getId(), settlement);

        order.setPrice(fillPrice);
        order.setFeeAmount(execution.fee());
        order.setUsdPerGbp(execution.usdPerGbp());
        if (settlement != SupportedCurrency.USD) {
            order.setSettlementAmount(execution.settlementAmount()); // what actually moved, at the fill-time rate
        }
        order.setExecutedAt(Instant.now());
        order.setStatus(OrderStatus.FILLED);
        orderRepository.save(order);
        placement.cancelLinked(order);
        placement.placeExits(portfolio, ticker, order.getQuantity(), new Exits(order.getTakeProfitPrice(), order.getStopLossPrice()), settlement);

        log.info("Filled pending {} {} order {} for {} at {}", order.getKind(), order.getType(), order.getId(), ticker.getSymbol(), fillPrice);
    }

    private void rejectOrder(Long orderId, String reason) {
        try {
            UserNotice notice = perOrderTransaction.execute(tx -> {
                Long portfolioId = orderRepository.findPortfolioIdById(orderId).orElse(null);
                if (portfolioId == null) return null;
                portfolioRepository.findByIdForUpdate(portfolioId).orElseThrow();
                Order order = orderRepository.findById(orderId).orElse(null);
                if (order == null || order.getStatus() != OrderStatus.PENDING) return null;

                reservations.release(order);
                String shortReason = reason == null ? "Order could not be filled"
                        : reason.substring(0, Math.min(reason.length(), 250));
                order.setStatus(OrderStatus.REJECTED);
                order.setRejectionReason(shortReason);
                orderRepository.save(order);
                placement.cancelLinked(order);
                return new UserNotice(order.getPortfolio().getUser().getId(), new OrderRejectedMessage(
                        "ORDER_REJECTED", order.getId(), order.getTicker().getSymbol(),
                        order.getType(), order.getQuantity(), shortReason),
                        confirmedEmailOf(order),
                        "Order rejected: " + describeOrder(order),
                        "Your order to " + describeOrder(order) + " could not be filled: " + shortReason + "\n\n"
                                + "The money or shares it was holding have been released.\n"
                                + "See your orders in Meridian: " + publicUrl);
            });
            if (notice != null) {
                sendToUser(notice);
            }
        } catch (RuntimeException e) {
            log.warn("Failed to reject pending order {}", orderId, e);
        }
    }

    // What to tell the user's browser once a change has committed. Built
    // inside the transaction (lazy relations are only readable there) and
    // sent after it, so nobody is told about something that later rolled back.
    // `emailTo` is set only for a confirmed address; the email covers what happens while nobody is looking.
    private record UserNotice(Long userId, Object message, String emailTo, String emailSubject, String emailBody) {
        UserNotice(Long userId, Object message) {
            this(userId, message, null, null, null);
        }
    }

    private String confirmedEmailOf(Order order) {
        var user = order.getPortfolio().getUser();
        return user.isEmailVerified() ? user.getEmail() : null;
    }

    private String describeOrder(Order order) {
        String side = order.getType() == OrderType.BUY ? "buy" : "sell";
        return side + " " + order.getQuantity().stripTrailingZeros().toPlainString() + " " + order.getTicker().getSymbol();
    }

    private void sendToUser(UserNotice notice) {
        try {
            priceWebSocketHandler.broadcastToUser(notice.userId(), objectMapper.writeValueAsString(notice.message()));
        } catch (Exception e) {
            log.warn("Failed to send order notification to user {}", notice.userId(), e);
        }
        emailNotifier.send(notice.emailTo(), notice.emailSubject(), notice.emailBody());
    }
}
