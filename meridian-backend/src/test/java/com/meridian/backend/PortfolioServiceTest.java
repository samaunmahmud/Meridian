package com.meridian.backend;

import com.meridian.backend.dto.OrderRequest;
import com.meridian.backend.dto.OrderResponse;
import com.meridian.backend.dto.TransactionResponse;
import com.meridian.backend.exception.InsufficientFundsException;
import com.meridian.backend.exception.InvalidRequestException;
import com.meridian.backend.exception.InsufficientSharesException;
import com.meridian.backend.model.Holding;
import com.meridian.backend.model.OrderKind;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.model.Portfolio;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.model.TransactionType;
import com.meridian.backend.model.User;
import com.meridian.backend.service.PortfolioService;
import com.meridian.backend.service.OrderService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PortfolioServiceTest extends IntegrationTestBase {

    @Autowired PortfolioService portfolioService;
    @Autowired OrderService orderService;

    private OrderRequest market(Ticker t, OrderType type, String qty) {
        return new OrderRequest(t.getSymbol(), type, OrderKind.MARKET, new BigDecimal(qty), null, null);
    }

    @Test
    void marketBuyDebitsCostAndCommissionAndCreatesHolding() {
        User user = newUser("1000.00");
        Ticker ticker = newTicker("100.00");

        OrderResponse order = orderService.placeOrder(market(ticker, OrderType.BUY, "2"), user);

        assertThat(order.feeAmount()).isEqualByComparingTo("1.00"); // 0.25% of 200 = 0.50, minimum is 1.00
        Portfolio portfolio = portfolioOf(user);
        assertThat(portfolio.getCashBalance()).isEqualByComparingTo("799.00");
        Holding holding = holdingRepository.findByPortfolioIdAndTickerId(portfolio.getId(), ticker.getId()).orElseThrow();
        assertThat(holding.getQuantity()).isEqualByComparingTo("2");
        assertThat(holding.getAvgCost()).isEqualByComparingTo("100.00");

        List<TransactionResponse> ledger = portfolioService.getTransactionHistory(user);
        assertThat(ledger).extracting(TransactionResponse::type)
                .containsExactlyInAnyOrder(TransactionType.BUY, TransactionType.FEE);
    }

    @Test
    void buyWithInsufficientFundsChangesNothing() {
        User user = newUser("50.00");
        Ticker ticker = newTicker("100.00");

        assertThatThrownBy(() -> orderService.placeOrder(market(ticker, OrderType.BUY, "1"), user))
                .isInstanceOf(InsufficientFundsException.class);

        assertThat(portfolioOf(user).getCashBalance()).isEqualByComparingTo("50.00");
        assertThat(orderService.getOrderHistory(user)).isEmpty();
        assertThat(holdingRepository.findByPortfolioId(portfolioOf(user).getId())).isEmpty();
    }

    @Test
    void marketSellCreditsProceedsMinusCommissionAndReportsRealizedPnL() {
        User user = newUser("0.00");
        Ticker ticker = newTicker("100.00");
        holdingRepository.save(new Holding(portfolioOf(user), ticker, new BigDecimal("3"), new BigDecimal("80.00")));

        OrderResponse order = orderService.placeOrder(market(ticker, OrderType.SELL, "3"), user);

        assertThat(order.realizedPnL()).isEqualByComparingTo("60.00"); // (100 - 80) * 3
        assertThat(portfolioOf(user).getCashBalance()).isEqualByComparingTo("299.00"); // 300 - $1.00 minimum fee
        assertThat(holdingRepository.findByPortfolioId(portfolioOf(user).getId())).isEmpty();
    }

    @Test
    void aSaleTooSmallToCoverItsCommissionIsRefused() {
        // Commission has a $1.00 floor. Nibbling a tenth of a share at $5 raises 50p, so the sale used to take a
        // net 50p OFF the cash balance: money leaving on a sale, with nothing said about it.
        User user = newUser("0.00");
        Ticker ticker = newTicker("5.00");
        holdingRepository.save(new Holding(portfolioOf(user), ticker, new BigDecimal("3"), new BigDecimal("4.00")));

        assertThatThrownBy(() -> orderService.placeOrder(market(ticker, OrderType.SELL, "0.1"), user))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("cost you more than it pays");

        assertThat(portfolioOf(user).getCashBalance()).isEqualByComparingTo("0.00");
        Holding untouched = holdingRepository.findByPortfolioIdAndTickerId(portfolioOf(user).getId(), ticker.getId())
                .orElseThrow();
        assertThat(untouched.getQuantity()).isEqualByComparingTo("3"); // nothing sold, nothing charged
    }

    @Test
    void aHoldingWorthLessThanTheCommissionCanStillBeClosed() {
        // The refusal above must not strand anyone. A holding worth less than the commission would be unsellable if
        // closing it were refused too, and being stuck with it is worse than paying to be rid of it, so selling the
        // lot is allowed even though the cash balance falls.
        User user = newUser("10.00");
        Ticker ticker = newTicker("5.00");
        holdingRepository.save(new Holding(portfolioOf(user), ticker, new BigDecimal("0.1"), new BigDecimal("4.00")));

        OrderResponse order = orderService.placeOrder(market(ticker, OrderType.SELL, "0.1"), user);

        assertThat(order.feeAmount()).isEqualByComparingTo("1.00");
        // 50p in, $1.00 of commission out: down 50p, and the seller asked for it.
        assertThat(portfolioOf(user).getCashBalance()).isEqualByComparingTo("9.50");
        assertThat(holdingRepository.findByPortfolioId(portfolioOf(user).getId())).isEmpty();
    }

    @Test
    void sellingMoreThanOwnedIsRejected() {
        User user = newUser("0.00");
        Ticker ticker = newTicker("100.00");
        holdingRepository.save(new Holding(portfolioOf(user), ticker, new BigDecimal("1"), new BigDecimal("80.00")));

        assertThatThrownBy(() -> orderService.placeOrder(market(ticker, OrderType.SELL, "2"), user))
                .isInstanceOf(InsufficientSharesException.class);
    }
}
