package com.meridian.backend;

import com.meridian.backend.dto.ExecutionEstimateResponse;
import com.meridian.backend.exception.InvalidRequestException;
import com.meridian.backend.dto.OrderRequest;
import com.meridian.backend.dto.OrderResponse;
import com.meridian.backend.model.DailyBar;
import com.meridian.backend.model.Order;
import com.meridian.backend.model.OrderKind;
import com.meridian.backend.model.OrderStatus;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.model.User;
import com.meridian.backend.repository.DailyBarRepository;
import com.meridian.backend.service.ExecutionModel;
import com.meridian.backend.service.OrderService;
import com.meridian.backend.service.PendingOrderFiller;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A market order does not get the price on the screen: it crosses the spread, and a big one moves the
 * market against itself. Both are estimated from the ticker's own trading days (see ExecutionCosts).
 */
class ExecutionCostTest extends IntegrationTestBase {

    @Autowired OrderService orderService;
    @Autowired PendingOrderFiller pendingOrderFiller;
    @Autowired DailyBarRepository dailyBarRepository;
    @Autowired ExecutionModel executionModel;

    /**
     * Twenty days that wander around a hundred dollars with a 0.8% range each, and a volume so the
     * size term has an input. Days of an identical range and no drift are a special case the
     * estimators read as all spread and no volatility, which is not what a real ticker looks like.
     */
    private void giveItAHistory(Ticker ticker, long volume) {
        LocalDate day = LocalDate.of(2026, 11, 2);
        for (int i = 0; i < 20; i++) {
            BigDecimal close = BigDecimal.valueOf(100 + 2 * Math.sin(i)).setScale(4, RoundingMode.HALF_UP);
            dailyBarRepository.save(new DailyBar(ticker, day.plusDays(i),
                    close.multiply(new BigDecimal("1.004")).setScale(4, RoundingMode.HALF_UP),
                    close.multiply(new BigDecimal("0.996")).setScale(4, RoundingMode.HALF_UP),
                    close, volume, Instant.now()));
        }
    }

    private OrderResponse market(User user, Ticker ticker, OrderType type, String quantity) {
        return orderService.placeOrder(new OrderRequest(ticker.getSymbol(), type, OrderKind.MARKET,
                new BigDecimal(quantity), null, null, null, null, null, null), user);
    }

    @Test
    void aMarketBuyFillsAboveTheScreenPriceAndTheOrderRemembersWhy() {
        User user = newUser("100000");
        Ticker ticker = newTicker("100.00");
        giveItAHistory(ticker, 5_000_000L);

        OrderResponse response = market(user, ticker, OrderType.BUY, "100");

        assertThat(response.referencePrice()).isEqualByComparingTo("100.00");
        assertThat(response.price()).isGreaterThan(new BigDecimal("100.00"));
        assertThat(response.spreadCost()).isGreaterThan(BigDecimal.ZERO);
        assertThat(response.impactCost()).isGreaterThan(BigDecimal.ZERO);
        assertThat(response.price()).isEqualByComparingTo(
                response.referencePrice().add(response.spreadCost()).add(response.impactCost()));
        // The cash that left matches the price it actually filled at, not the screen price.
        assertThat(holdingRepository.findByPortfolioIdAndTickerId(portfolioOf(user).getId(), ticker.getId())
                .orElseThrow().getAvgCost()).isEqualByComparingTo(response.price());
    }

    @Test
    void aMarketSellFillsBelowItByTheSameAmount() {
        User user = newUser("100000");
        Ticker ticker = newTicker("100.00");
        giveItAHistory(ticker, 5_000_000L);
        market(user, ticker, OrderType.BUY, "100");

        OrderResponse sell = market(user, ticker, OrderType.SELL, "100");

        assertThat(sell.price()).isLessThan(new BigDecimal("100.00"));
        assertThat(new BigDecimal("100.00").subtract(sell.price()))
                .isEqualByComparingTo(sell.spreadCost().add(sell.impactCost()));
    }

    @Test
    void theBiggerTheOrderTheWorseThePrice() {
        User user = newUser("10000000");
        Ticker ticker = newTicker("100.00");
        giveItAHistory(ticker, 1_000_000L);

        OrderResponse small = market(user, ticker, OrderType.BUY, "100");
        OrderResponse large = market(user, ticker, OrderType.BUY, "40000");

        assertThat(large.impactCost()).isGreaterThan(small.impactCost());
        // Four hundred times the order is twenty times the impact, not four hundred times.
        assertThat(large.impactCost()).isLessThan(small.impactCost().multiply(new BigDecimal("400")));
        assertThat(large.price()).isGreaterThan(small.price());
    }

    @Test
    void aTickerWithNoHistoryFillsAtTheLastTradedPriceExactlyAsBefore() {
        User user = newUser("100000");
        Ticker ticker = newTicker("100.00");

        OrderResponse response = market(user, ticker, OrderType.BUY, "100");

        assertThat(response.price()).isEqualByComparingTo("100.00");
        assertThat(response.spreadCost()).isEqualByComparingTo("0");
        assertThat(response.impactCost()).isEqualByComparingTo("0");
    }

    @Test
    void aLimitOrderRestsInTheBookSoItEarnsTheSpreadRatherThanPayingIt() {
        User user = newUser("100000");
        Ticker ticker = newTicker("100.00");
        giveItAHistory(ticker, 5_000_000L);

        OrderResponse pending = orderService.placeOrder(new OrderRequest(ticker.getSymbol(), OrderType.BUY,
                OrderKind.LIMIT, new BigDecimal("100"), new BigDecimal("99.00"), null, null, null, null, null), user);
        setPrice(ticker, "98.50");
        pendingOrderFiller.checkPendingOrders(ticker, new BigDecimal("98.50"));

        Order filled = orderRepository.findById(pending.id()).orElseThrow();
        assertThat(filled.getStatus()).isEqualTo(OrderStatus.FILLED);
        assertThat(filled.getPrice()).isEqualByComparingTo("98.50");
        assertThat(filled.getReferencePrice()).isNull();
        assertThat(filled.getSpreadCost()).isNull();
    }

    @Test
    void aStopLossIsAMarketOrderOnceItTriggersAndPaysWhatOneCosts() {
        User user = newUser("100000");
        Ticker ticker = newTicker("100.00");
        giveItAHistory(ticker, 5_000_000L);
        market(user, ticker, OrderType.BUY, "100");

        OrderResponse stop = orderService.placeOrder(new OrderRequest(ticker.getSymbol(), OrderType.SELL,
                OrderKind.STOP_LOSS, new BigDecimal("100"), null, new BigDecimal("95.00"), null, null, null, null),
                user);
        setPrice(ticker, "94.00");
        pendingOrderFiller.checkPendingOrders(ticker, new BigDecimal("94.00"));

        Order filled = orderRepository.findById(stop.id()).orElseThrow();
        assertThat(filled.getStatus()).isEqualTo(OrderStatus.FILLED);
        assertThat(filled.getReferencePrice()).isEqualByComparingTo("94.00");
        assertThat(filled.getPrice()).isLessThan(new BigDecimal("94.00"));
        assertThat(filled.getPrice()).as("the stop price is not a guarantee, and now the app shows that")
                .isLessThan(new BigDecimal("95.00"));
    }

    @Test
    void theEstimateForTheOrderTicketSaysWhatItWasWorkedOutFrom() {
        Ticker ticker = newTicker("100.00");
        giveItAHistory(ticker, 5_000_000L);

        ExecutionEstimateResponse estimate = executionModel.estimateFor(ticker.getSymbol(), OrderType.BUY,
                new BigDecimal("1000"));

        assertThat(estimate.symbol()).isEqualTo(ticker.getSymbol());
        assertThat(estimate.daysOfHistory()).isEqualTo(20);
        assertThat(estimate.dayVolume()).isEqualTo(5_000_000L);
        assertThat(estimate.referencePrice()).isEqualByComparingTo("100.00");
        assertThat(estimate.estimatedFill()).isGreaterThan(estimate.referencePrice());
        assertThat(estimate.totalForOrder())
                .isEqualByComparingTo(estimate.totalCost().multiply(new BigDecimal("1000")));
        assertThat(estimate.totalBps()).isGreaterThan(BigDecimal.ZERO);
        assertThat(estimate.basis()).contains("daily high and low range").contains("square-root law");
    }

    @Test
    void anEstimateForNothingIsRefused() {
        Ticker ticker = newTicker("100.00");

        assertThatThrownBy(() -> executionModel.estimateFor(ticker.getSymbol(), OrderType.BUY, BigDecimal.ZERO))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("greater than zero");
    }

    @Test
    void aTickerWithoutAVolumeIsChargedTheSpreadAndToldWhyTheRestIsMissing() {
        Ticker ticker = newTicker("100.00");
        giveItAHistory(ticker, 0L);          // saved without a volume the provider never gave
        dailyBarRepository.findAll().forEach(bar -> {
            bar.setVolume(null);
            dailyBarRepository.save(bar);
        });

        ExecutionEstimateResponse estimate = executionModel.estimateFor(ticker.getSymbol(), OrderType.BUY,
                new BigDecimal("1000"));

        assertThat(estimate.dayVolume()).isNull();
        assertThat(estimate.spreadCost()).isGreaterThan(BigDecimal.ZERO);
        assertThat(estimate.impactCost()).isEqualByComparingTo("0");
        assertThat(estimate.basis()).contains("no volume for it");
    }
}
