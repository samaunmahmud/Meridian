package com.meridian.backend.service;

import com.meridian.backend.dto.OrderResponse;
import com.meridian.backend.exception.InvalidRequestException;
import com.meridian.backend.model.Order;
import com.meridian.backend.model.OrderKind;
import com.meridian.backend.model.OrderStatus;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.model.Portfolio;
import com.meridian.backend.model.SupportedCurrency;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.repository.OrderRepository;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;

/**
 * Creates orders of every kind: checks the terms, holds what they need and saves them. Market orders are also executed
 * here. The caller holds the portfolio lock and the transaction, so a refused order leaves nothing behind.
 */
@Component
class OrderPlacement {

    // Extra cash held for a market buy queued while the market is closed (the price can gap at the open).
    private static final BigDecimal QUEUED_BUY_CUSHION = new BigDecimal("0.10");
    private static final BigDecimal MIN_TRAIL_PERCENT = new BigDecimal("0.5");
    private static final BigDecimal MAX_TRAIL_PERCENT = new BigDecimal("50");

    private final OrderRepository orderRepository;
    private final TradePrices prices;
    private final OrderReservations reservations;
    private final TradeExecutor executor;
    private final ExecutionModel executionModel;
    private final TradingMetrics metrics;

    OrderPlacement(OrderRepository orderRepository,
                   TradePrices prices,
                   OrderReservations reservations,
                   TradeExecutor executor,
                   ExecutionModel executionModel,
                   TradingMetrics metrics) {
        this.orderRepository = orderRepository;
        this.prices = prices;
        this.reservations = reservations;
        this.executor = executor;
        this.executionModel = executionModel;
        this.metrics = metrics;
    }

    // The order is saved first (so BUY/SELL/FEE transactions can reference
    // its id) inside this @Transactional method — if execution then throws
    // (e.g. insufficient funds), the whole transaction rolls back and no
    // order row survives.
    OrderResponse placeMarketOrder(Portfolio portfolio, Ticker ticker, OrderType type, BigDecimal quantity,
                                   SupportedCurrency settlement, Exits exits) {
        BigDecimal currentPrice = prices.tradable(ticker);
        // A market order does not get the price on the screen: it crosses the spread, and a large one
        // moves the market against itself. Both are estimated from this ticker's own trading days.
        ExecutionCosts.Cost cost = executionModel.costOf(ticker, type, quantity, currentPrice);
        metrics.executionCost(cost.totalBps());
        BigDecimal fillPrice = cost.fillPrice();
        Instant executedAt = Instant.now();
        Order order = new Order(portfolio, ticker, type, quantity, fillPrice, executedAt);
        order.setExecutionCost(cost.referencePrice(), cost.spreadCost(), cost.impactCost());
        order = orderRepository.save(order);

        TradeExecutor.TradeExecution execution = type == OrderType.BUY
                ? executor.buy(portfolio, ticker, quantity, fillPrice, order.getId(), settlement)
                : executor.sell(portfolio, ticker, quantity, fillPrice, order.getId(), settlement);

        order.setFeeAmount(execution.fee());
        order.setUsdPerGbp(execution.usdPerGbp());
        if (settlement != SupportedCurrency.USD) {
            order.setSettlementCurrency(settlement);
            order.setSettlementAmount(execution.settlementAmount());
        }
        order.setExits(exits.takeProfit(), exits.stopLoss());
        order = orderRepository.save(order);
        placeExits(portfolio, ticker, quantity, exits, settlement);

        return OrderResponses.of(order, execution.realizedPnL());
    }

    // LIMIT and STOP_LOSS orders don't fill immediately — they sit PENDING
    // until PendingOrderFiller sees a matching price. The funds/shares
    // they'd need are reserved right away so they can't also be promised to
    // a different order placed in the meantime.
    //
    // `settlement` is the wallet the order pays from (buy) or into (sell) when
    // it fills. A buy reserves its money in that wallet's own currency, worked
    // out at today's exchange rate; if the rate moves against the user before
    // the order fills and the wallet can no longer cover it, the fill is
    // rejected (see PendingOrderFiller) rather than overdrawing the wallet.
    OrderResponse placePendingOrder(Portfolio portfolio, Ticker ticker, OrderType type, OrderKind kind,
                                    BigDecimal quantity, BigDecimal limitPrice, BigDecimal stopPrice,
                                    BigDecimal trailPercent, SupportedCurrency settlement, Exits exits) {
        if (kind == OrderKind.LIMIT) {
            if (limitPrice == null || limitPrice.compareTo(BigDecimal.ZERO) <= 0) {
                throw new InvalidRequestException("A limit order requires a positive limit price");
            }
        } else if (kind == OrderKind.STOP_LOSS) {
            if (stopPrice == null || stopPrice.compareTo(BigDecimal.ZERO) <= 0) {
                throw new InvalidRequestException("A stop-loss order requires a positive stop price");
            }
            if (type != OrderType.SELL) {
                throw new InvalidRequestException("Stop-loss orders are only supported on the sell side");
            }
        }

        BigDecimal reservedAmount = null;
        if (type == OrderType.BUY) {
            // Hold the price AND the commission. The order can fill at any
            // price up to the limit, and the fee only grows with the price,
            // so notional + fee at the limit is the most it can ever cost.
            // (Reserving just the price left orders that used all the user's
            // cash unable to ever pay their own fee.)
            // A queued market order has no limit: hold the last price plus a cushion for the
            // opening gap. Whatever is not needed is released when it fills, and if the open
            // is beyond the cushion the fill is rejected rather than overdrawing (see PendingOrderFiller).
            BigDecimal basis = kind == OrderKind.MARKET
                    ? prices.current(ticker).multiply(BigDecimal.ONE.add(QUEUED_BUY_CUSHION))
                    : limitPrice;
            reservedAmount = reservations.holdCash(portfolio, basis, quantity, settlement);
        } else {
            reservations.holdShares(portfolio, ticker, quantity, settlement);
        }

        Order order = new Order(portfolio, ticker, type, kind, quantity, limitPrice, stopPrice, Instant.now());
        order.setReservedAmount(reservedAmount); // in the settlement currency
        order.setTrailPercent(trailPercent);
        order.setExits(exits.takeProfit(), exits.stopLoss());
        if (settlement != SupportedCurrency.USD) {
            order.setSettlementCurrency(settlement);
        }
        order = orderRepository.save(order);

        return OrderResponses.of(order, null);
    }

    // A trailing stop starts with its stop trailPercent below the current price;
    // from then on it works like a stop-loss whose stop is raised on every new
    // high (see PendingOrderFiller). It needs a fresh price to start from.
    OrderResponse placeTrailingStop(Portfolio portfolio, Ticker ticker, OrderType type, BigDecimal quantity,
                                            BigDecimal trailPercent, SupportedCurrency settlement) {
        if (type != OrderType.SELL) {
            throw new InvalidRequestException("Trailing stop orders are only supported on the sell side");
        }
        if (trailPercent == null || trailPercent.compareTo(MIN_TRAIL_PERCENT) < 0 || trailPercent.compareTo(MAX_TRAIL_PERCENT) > 0) {
            throw new InvalidRequestException("The trail must be between " + MIN_TRAIL_PERCENT.toPlainString()
                    + "% and " + MAX_TRAIL_PERCENT.toPlainString() + "%");
        }
        BigDecimal percent = trailPercent.setScale(3, RoundingMode.HALF_UP);
        BigDecimal stop = trailingStopFor(prices.tradable(ticker), percent);
        return placePendingOrder(portfolio, ticker, type, OrderKind.TRAILING_STOP, quantity, null, stop, percent, settlement, Exits.NONE);
    }

    static BigDecimal trailingStopFor(BigDecimal price, BigDecimal trailPercent) {
        BigDecimal keep = BigDecimal.ONE.subtract(trailPercent.movePointLeft(2));
        return price.multiply(keep).setScale(4, RoundingMode.HALF_UP);
    }

    // A take-profit and a stop-loss on shares already owned. The response is the half that was asked for by `kind`.
    OrderResponse placeSellPair(Portfolio portfolio, Ticker ticker, OrderKind kind, BigDecimal quantity,
                                        BigDecimal limitPrice, BigDecimal stopPrice, Exits exits, SupportedCurrency settlement) {
        boolean limitWithStop = kind == OrderKind.LIMIT && exits.takeProfit() == null;
        boolean stopWithLimit = kind == OrderKind.STOP_LOSS && exits.stopLoss() == null;
        if (!limitWithStop && !stopWithLimit) {
            throw new InvalidRequestException(
                    "To sell with both, send a limit order with a stop-loss price or a stop-loss order with a take-profit price");
        }
        Exits both = limitWithStop ? new Exits(limitPrice, exits.stopLoss()) : new Exits(exits.takeProfit(), stopPrice);
        ExitPair pair = openPair(portfolio, ticker, quantity, both, settlement);
        return OrderResponses.of(limitWithStop ? pair.takeProfit() : pair.stopLoss(), null);
    }

    record ExitPair(Order takeProfit, Order stopLoss) {
    }

    // Two sell orders on the same shares, reserved once between them (see Order.linkedOrderId).
    ExitPair openPair(Portfolio portfolio, Ticker ticker, BigDecimal quantity, Exits exits, SupportedCurrency settlement) {
        if (exits.takeProfit() == null || exits.takeProfit().signum() <= 0 || exits.stopLoss() == null || exits.stopLoss().signum() <= 0) {
            throw new InvalidRequestException("Take-profit and stop-loss prices must be greater than zero");
        }
        if (exits.takeProfit().compareTo(exits.stopLoss()) <= 0) {
            throw new InvalidRequestException("The take-profit must be above the stop-loss");
        }
        reservations.holdShares(portfolio, ticker, quantity, settlement);
        Instant now = Instant.now();
        Order takeProfit = new Order(portfolio, ticker, OrderType.SELL, OrderKind.LIMIT, quantity, exits.takeProfit(), null, now);
        Order stopLoss = new Order(portfolio, ticker, OrderType.SELL, OrderKind.STOP_LOSS, quantity, null, exits.stopLoss(), now);
        if (settlement != SupportedCurrency.USD) {
            takeProfit.setSettlementCurrency(settlement);
            stopLoss.setSettlementCurrency(settlement);
        }
        takeProfit = orderRepository.save(takeProfit);
        stopLoss = orderRepository.save(stopLoss);
        takeProfit.setLinkedOrderId(stopLoss.getId());
        stopLoss.setLinkedOrderId(takeProfit.getId());
        return new ExitPair(orderRepository.save(takeProfit), orderRepository.save(stopLoss));
    }

    // Puts a filled buy's exits in place, in the same transaction, so the shares are never held without them.
    void placeExits(Portfolio portfolio, Ticker ticker, BigDecimal quantity, Exits exits, SupportedCurrency settlement) {
        if (exits.takeProfit() != null && exits.stopLoss() != null) {
            openPair(portfolio, ticker, quantity, exits, settlement);
        } else if (exits.takeProfit() != null) {
            placePendingOrder(portfolio, ticker, OrderType.SELL, OrderKind.LIMIT, quantity, exits.takeProfit(), null, null, settlement, Exits.NONE);
        } else if (exits.stopLoss() != null) {
            placePendingOrder(portfolio, ticker, OrderType.SELL, OrderKind.STOP_LOSS, quantity, null, exits.stopLoss(), null, settlement, Exits.NONE);
        }
    }

    // Closes the other half of a pair. The shares were reserved once for both, and whoever closes the first half
    // has already released them, so there is nothing to release here.
    void cancelLinked(Order order) {
        if (order.getLinkedOrderId() == null) return;
        orderRepository.findById(order.getLinkedOrderId())
                .filter(other -> other.getStatus() == OrderStatus.PENDING)
                .ifPresent(other -> {
                    other.setStatus(OrderStatus.CANCELLED);
                    other.setCancelledAt(Instant.now());
                    orderRepository.save(other);
                });
    }
}
