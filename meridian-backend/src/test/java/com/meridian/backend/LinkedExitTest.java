package com.meridian.backend;

import com.meridian.backend.dto.OrderRequest;
import com.meridian.backend.dto.OrderResponse;
import com.meridian.backend.dto.ReplaceOrderRequest;
import com.meridian.backend.exception.InsufficientSharesException;
import com.meridian.backend.exception.InvalidRequestException;
import com.meridian.backend.model.Holding;
import com.meridian.backend.model.Order;
import com.meridian.backend.model.OrderKind;
import com.meridian.backend.model.OrderStatus;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.model.SupportedCurrency;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.model.User;
import com.meridian.backend.service.OrderService;
import com.meridian.backend.service.PendingOrderFiller;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A take-profit and a stop-loss on the same shares: whichever closes first closes the other. */
class LinkedExitTest extends IntegrationTestBase {

    @Autowired OrderService orderService;
    @Autowired PendingOrderFiller pendingOrderFiller;

    private static BigDecimal n(String value) {
        return value == null ? null : new BigDecimal(value);
    }

    private OrderResponse order(User user, Ticker t, OrderType type, OrderKind kind, String qty, String limit, String stop,
                                String takeProfit, String stopLoss) {
        return orderService.placeOrder(new OrderRequest(t.getSymbol(), type, kind, n(qty), n(limit), n(stop),
                null, null, n(takeProfit), n(stopLoss)), user);
    }

    private User ownerOf(Ticker ticker, String quantity) {
        User user = newUser("0.00");
        holdingRepository.save(new Holding(portfolioOf(user), ticker, n(quantity), n("80.00")));
        return user;
    }

    private Order stored(Long id) {
        return orderRepository.findById(id).orElseThrow();
    }

    private List<Order> pending(User user) {
        return orderRepository.findByPortfolioIdAndStatusOrderByCreatedAtDesc(portfolioOf(user).getId(), OrderStatus.PENDING);
    }

    private BigDecimal reserved(User user, Ticker ticker) {
        return holdingRepository.findByPortfolioIdAndTickerId(portfolioOf(user).getId(), ticker.getId()).orElseThrow().getReservedQuantity();
    }

    private void tick(Ticker ticker, String price) {
        setPrice(ticker, price);
        pendingOrderFiller.checkPendingOrders(ticker, n(price));
    }

    @Test
    void thePairReservesTheSharesOnceAndFillingOneCancelsTheOther() {
        Ticker ticker = newTicker("100.00");
        User user = ownerOf(ticker, "5");

        OrderResponse takeProfit = order(user, ticker, OrderType.SELL, OrderKind.LIMIT, "5", "120", null, null, "90");
        assertThat(pending(user)).hasSize(2);
        assertThat(reserved(user, ticker)).isEqualByComparingTo("5"); // not 10
        Order stop = stored(takeProfit.linkedOrderId());
        assertThat(stop.getKind()).isEqualTo(OrderKind.STOP_LOSS);
        assertThat(stop.getLinkedOrderId()).isEqualTo(takeProfit.id());

        tick(ticker, "110.00");
        assertThat(pending(user)).hasSize(2);

        tick(ticker, "125.00");
        assertThat(stored(takeProfit.id()).getStatus()).isEqualTo(OrderStatus.FILLED);
        assertThat(stored(stop.getId()).getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(holdingRepository.findByPortfolioId(portfolioOf(user).getId())).isEmpty();

        BigDecimal cash = portfolioOf(user).getCashBalance();
        tick(ticker, "50.00"); // the cancelled stop must not sell anything
        assertThat(portfolioOf(user).getCashBalance()).isEqualByComparingTo(cash);
    }

    @Test
    void theStopSideWorksTheSameWayAndLeavesOtherSharesAlone() {
        Ticker ticker = newTicker("100.00");
        User user = ownerOf(ticker, "8");
        OrderResponse stop = order(user, ticker, OrderType.SELL, OrderKind.STOP_LOSS, "5", null, "90", "120", null);

        tick(ticker, "88.00");
        assertThat(stored(stop.id()).getStatus()).isEqualTo(OrderStatus.FILLED);
        assertThat(stored(stop.linkedOrderId()).getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(reserved(user, ticker)).isEqualByComparingTo("0");
    }

    @Test
    void cancellingOneHalfCancelsBothAndFreesTheSharesOnce() {
        Ticker ticker = newTicker("100.00");
        User user = ownerOf(ticker, "5");
        order(user, ticker, OrderType.SELL, OrderKind.LIMIT, "2", "130", null, null, null); // an unrelated order keeps its 2
        OrderResponse half = order(user, ticker, OrderType.SELL, OrderKind.LIMIT, "3", "120", null, null, "90");

        orderService.cancelOrder(half.linkedOrderId(), user);

        assertThat(stored(half.id()).getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(reserved(user, ticker)).isEqualByComparingTo("2");
    }

    @Test
    void changingOneHalfKeepsThePairTogether() {
        Ticker ticker = newTicker("100.00");
        User user = ownerOf(ticker, "5");
        OrderResponse half = order(user, ticker, OrderType.SELL, OrderKind.LIMIT, "5", "120", null, null, "90");

        OrderResponse changed = orderService.replaceOrder(half.id(), new ReplaceOrderRequest(n("4"), n("130"), null, null), user);

        assertThat(changed.limitPrice()).isEqualByComparingTo("130");
        Order stop = stored(changed.linkedOrderId());
        assertThat(stop.getStopPrice()).isEqualByComparingTo("90");
        assertThat(stop.getQuantity()).isEqualByComparingTo("4");
        assertThat(pending(user)).hasSize(2);
        assertThat(reserved(user, ticker)).isEqualByComparingTo("4");

        assertThatThrownBy(() -> orderService.replaceOrder(changed.id(), new ReplaceOrderRequest(n("9"), n("130"), null, null), user))
                .isInstanceOf(InsufficientSharesException.class);
        assertThat(stored(changed.id()).getStatus()).isEqualTo(OrderStatus.PENDING); // rolled back
        assertThat(stored(stop.getId()).getStatus()).isEqualTo(OrderStatus.PENDING);
    }

    @Test
    void aMarketBuyPutsItsExitsInPlaceAtOnce() {
        Ticker ticker = newTicker("100.00");
        User user = newUser("1000.00");

        OrderResponse buy = order(user, ticker, OrderType.BUY, OrderKind.MARKET, "3", null, null, "120", "90");

        assertThat(buy.status()).isEqualTo(OrderStatus.FILLED);
        assertThat(pending(user)).hasSize(2).allSatisfy(o -> assertThat(o.getLinkedOrderId()).isNotNull());
        assertThat(reserved(user, ticker)).isEqualByComparingTo("3");
    }

    @Test
    void aLimitBuyPlacesItsExitsOnlyWhenItFills() {
        Ticker ticker = newTicker("100.00");
        User user = newUser("1000.00");
        OrderResponse buy = order(user, ticker, OrderType.BUY, OrderKind.LIMIT, "2", "95", null, "120", "90");
        assertThat(pending(user)).hasSize(1);

        tick(ticker, "94.00");

        assertThat(stored(buy.id()).getStatus()).isEqualTo(OrderStatus.FILLED);
        assertThat(pending(user)).extracting(Order::getKind).containsExactlyInAnyOrder(OrderKind.LIMIT, OrderKind.STOP_LOSS);
        tick(ticker, "89.00");
        assertThat(pending(user)).isEmpty();
        assertThat(holdingRepository.findByPortfolioId(portfolioOf(user).getId())).isEmpty();
    }

    @Test
    void aBuyCanHaveJustOneExit() {
        Ticker ticker = newTicker("100.00");
        User user = newUser("1000.00");
        order(user, ticker, OrderType.BUY, OrderKind.MARKET, "1", null, null, null, "90");
        assertThat(pending(user)).singleElement().satisfies(o -> {
            assertThat(o.getKind()).isEqualTo(OrderKind.STOP_LOSS);
            assertThat(o.getLinkedOrderId()).isNull();
        });
    }

    @Test
    void editingALimitBuyKeepsItsExits() {
        Ticker ticker = newTicker("100.00");
        User user = newUser("1000.00");
        OrderResponse buy = order(user, ticker, OrderType.BUY, OrderKind.LIMIT, "2", "95", null, "120", "90");

        OrderResponse changed = orderService.replaceOrder(buy.id(), new ReplaceOrderRequest(n("1"), n("92"), null, null), user);
        assertThat(changed.takeProfitPrice()).isEqualByComparingTo("120");
        assertThat(changed.stopLossPrice()).isEqualByComparingTo("90");
        assertThatThrownBy(() -> orderService.replaceOrder(changed.id(), new ReplaceOrderRequest(n("1"), n("85"), null, null), user))
                .isInstanceOf(InvalidRequestException.class); // the stop would be above the new limit
    }

    @Test
    void thePairPaysIntoTheChosenWallet() {
        setFxRate(SupportedCurrency.EUR, "1.10");
        Ticker ticker = newTicker("100.00");
        User user = ownerOf(ticker, "1");
        orderService.placeOrder(new OrderRequest(ticker.getSymbol(), OrderType.SELL, OrderKind.LIMIT, n("1"), n("120"), null,
                SupportedCurrency.EUR, null, null, n("90")), user);
        tick(ticker, "90.00");
        assertThat(balance(user, SupportedCurrency.EUR)).isPositive();
        assertThat(portfolioOf(user).getCashBalance()).isEqualByComparingTo("0");
    }

    @Test
    void pricesThatMakeNoSenseAreRefused() {
        Ticker ticker = newTicker("100.00");
        User seller = ownerOf(ticker, "5");
        User buyer = newUser("1000.00");
        assertThatThrownBy(() -> order(seller, ticker, OrderType.SELL, OrderKind.LIMIT, "5", "90", null, null, "95"))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("above the stop-loss");
        assertThatThrownBy(() -> order(seller, ticker, OrderType.SELL, OrderKind.MARKET, "5", null, null, "120", "90"))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> order(buyer, ticker, OrderType.BUY, OrderKind.MARKET, "1", null, null, "99", null))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("above 100.00");
        assertThatThrownBy(() -> order(buyer, ticker, OrderType.BUY, OrderKind.MARKET, "1", null, null, null, "101"))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("below 100.00");
        assertThat(pending(seller)).isEmpty();
        assertThat(reserved(seller, ticker)).isEqualByComparingTo("0");
        assertThat(portfolioOf(buyer).getCashBalance()).isEqualByComparingTo("1000.00"); // nothing was bought
    }
}
