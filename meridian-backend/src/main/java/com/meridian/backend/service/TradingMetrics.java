package com.meridian.backend.service;

import com.meridian.backend.model.OrderKind;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.repository.OrderRepository;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * What an operator needs to see while the site is running, as Prometheus metrics.
 *
 * <p>The question a monitor has to answer is not "is the process up" — the health check already
 * says that — but "is it still doing its job". For a trading app that is: are orders still filling,
 * how long are they taking, how many are being rejected and why, and is the price feed still being
 * answered. Each of those is a counter or a timer here, and each is tagged with the one or two
 * labels that make it worth alerting on.
 *
 * <p>Tags are kept to a small, fixed set of values. A tag whose values come from user input (a
 * ticker symbol, a user id) multiplies the number of time series by the number of users, which is
 * how monitoring bills and memory get out of hand.
 */
@Component
public class TradingMetrics {

    /** Why an order did not go through, as a tag value: a short, fixed set. */
    public enum Rejection {
        /** The money or the shares were not there. */
        FUNDS, SHARES,
        /** No price fresh enough to trade on, or no exchange rate. */
        PRICE_STALE,
        /** The price provider could not be reached or is over its allowance. */
        PROVIDER,
        /** The request itself was wrong: an unknown ticker, a bad quantity, an order already filled. */
        INVALID,
        /** The same idempotency key with a different request. */
        DUPLICATE,
        OTHER;

        /** Maps an exception to its reason by name, so this does not import every exception. */
        public static Rejection of(Throwable failure) {
            return switch (failure.getClass().getSimpleName()) {
                case "InsufficientFundsException" -> FUNDS;
                case "InsufficientSharesException" -> SHARES;
                case "PriceUnavailableException", "StalePriceException", "FxRateUnavailableException" -> PRICE_STALE;
                case "MarketDataUnavailableException", "MarketDataUnreachableException" -> PROVIDER;
                case "InvalidRequestException", "InvalidOrderStateException", "TickerNotFoundException",
                     "OrderNotFoundException" -> INVALID;
                case "IdempotencyKeyReusedException" -> DUPLICATE;
                default -> OTHER;
            };
        }
    }

    private final MeterRegistry registry;
    private final Timer placement;
    private final DistributionSummary executionCostBps;

    public TradingMetrics(MeterRegistry registry, OrderRepository orderRepository) {
        this.registry = registry;
        this.placement = Timer.builder("meridian.order.placement")
                .description("Time to place an order, from the controller to the saved row")
                .register(registry);
        this.executionCostBps = DistributionSummary.builder("meridian.execution.cost.bps")
                .description("What market orders paid in spread and impact, in basis points")
                .baseUnit("basis points")
                .register(registry);
        registry.gauge("meridian.orders.pending", orderRepository, OrderRepository::countPending);
    }

    /** An order that went through, market or pending. */
    public void placed(OrderType type, OrderKind kind, boolean filled) {
        registry.counter("meridian.orders",
                "type", type.name(), "kind", kind.name(), "outcome", filled ? "filled" : "pending").increment();
    }

    /** An order the service refused, by reason: the one to alert on when it jumps. */
    public void refused(OrderType type, OrderKind kind, Rejection why) {
        // A request refused for being nonsense may not even say which side it was.
        registry.counter("meridian.orders",
                "type", type == null ? "UNKNOWN" : type.name(),
                "kind", kind == null ? "UNKNOWN" : kind.name(),
                "outcome", "refused_" + why.name().toLowerCase(java.util.Locale.ROOT))
                .increment();
    }

    /** A pending order the scheduler filled or gave up on. */
    public void pendingResolved(OrderKind kind, String outcome) {
        registry.counter("meridian.pending.orders", "kind", kind.name(), "outcome", outcome).increment();
    }

    /** What a market order paid beyond the screen price, for the execution-cost model. */
    public void executionCost(BigDecimal basisPoints) {
        if (basisPoints != null) {
            executionCostBps.record(basisPoints.doubleValue());
        }
    }

    /** One call to the market data provider. */
    public void providerCall(String provider, String outcome) {
        registry.counter("meridian.marketdata.requests", "provider", provider, "outcome", outcome).increment();
    }

    /** Times one order placement, however it ends. */
    public Timer.Sample startPlacement() {
        return Timer.start(registry);
    }

    public void endPlacement(Timer.Sample sample) {
        sample.stop(placement);
    }
}
