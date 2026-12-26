package com.meridian.backend;

import com.meridian.backend.dto.BooksCheckResponse;
import com.meridian.backend.dto.ConvertRequest;
import com.meridian.backend.dto.OrderRequest;
import com.meridian.backend.dto.OrderResponse;
import com.meridian.backend.dto.ReplaceOrderRequest;
import com.meridian.backend.dto.TransactionResponse;
import com.meridian.backend.exception.InsufficientFundsException;
import com.meridian.backend.exception.InsufficientSharesException;
import com.meridian.backend.exception.InvalidRequestException;
import com.meridian.backend.model.OrderKind;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.model.SupportedCurrency;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.model.User;
import com.meridian.backend.service.BooksCheck;
import com.meridian.backend.service.OrderService;
import com.meridian.backend.service.PendingOrderFiller;
import com.meridian.backend.service.PortfolioService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Every stored balance must equal what its history adds up to, whatever the user did to get there. */
class BooksCheckTest extends IntegrationTestBase {

    @Autowired BooksCheck books;
    @Autowired OrderService orderService;
    @Autowired PendingOrderFiller pendingOrderFiller;
    @Autowired PortfolioService portfolioService;
    @Autowired JdbcTemplate jdbc;

    private OrderResponse place(User user, Ticker ticker, OrderType type, OrderKind kind, String quantity, String limit, String stop) {
        return orderService.placeOrder(new OrderRequest(ticker.getSymbol(), type, kind, new BigDecimal(quantity),
                limit == null ? null : new BigDecimal(limit), stop == null ? null : new BigDecimal(stop)), user);
    }

    private BigDecimal historyMinusBalance(User user) {
        return jdbc.queryForObject("select 10000 + coalesce(sum(t.amount), 0) - max(p.cash_balance) from portfolio p "
                + "left join transactions t on t.portfolio_id = p.id and t.currency = 'USD' where p.user_id = ?",
                BigDecimal.class, user.getId());
    }

    @Test
    void aNewAccountAddsUp() {
        BooksCheckResponse result = books.check(newUser("10000.00"));
        assertThat(result.balanced()).isTrue();
        assertThat(result.entriesChecked()).isZero();
        assertThat(result.differences()).isEmpty();
    }

    // Repeatable: the same seed always does the same things.
    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3, 4})
    void everythingStillAddsUpAfterHundredsOfRandomActions(long seed) {
        Random random = new Random(seed);
        User user = newUser("10000.00");
        setFxRate(SupportedCurrency.EUR, "1.1037");
        setFxRate(SupportedCurrency.GBP, "1.2791");
        List<Ticker> tickers = List.of(newTicker("37.1235"), newTicker("0.4567"), newTicker("212.35"));
        Map<Long, BigDecimal> prices = new HashMap<>();
        for (Ticker t : tickers) prices.put(t.getId(), new BigDecimal("40"));
        SupportedCurrency[] currencies = SupportedCurrency.values();
        int done = 0;

        for (int i = 0; i < 300; i++) {
            Ticker ticker = tickers.get(random.nextInt(tickers.size()));
            // halves of a share at four-decimal prices land exactly between two roundings, the hardest case
            BigDecimal quantity = new BigDecimal(random.nextInt(1, 12)).divide(BigDecimal.TWO);
            BigDecimal amount = new BigDecimal(random.nextInt(1, 400_000)).movePointLeft(4).add(BigDecimal.ONE);
            SupportedCurrency currency = currencies[random.nextInt(currencies.length)];
            BigDecimal price = prices.get(ticker.getId());
            BigDecimal below = price.multiply(new BigDecimal("0.97")).setScale(4, java.math.RoundingMode.DOWN);
            BigDecimal above = price.multiply(new BigDecimal("1.03")).setScale(4, java.math.RoundingMode.UP);
            try {
                switch (random.nextInt(11)) {
                    case 0, 1 -> orderService.placeOrder(new OrderRequest(ticker.getSymbol(), OrderType.BUY, OrderKind.MARKET, quantity, null, null, currency), user);
                    case 2 -> orderService.placeOrder(new OrderRequest(ticker.getSymbol(), OrderType.SELL, OrderKind.MARKET, quantity, null, null, currency), user);
                    case 3 -> orderService.placeOrder(new OrderRequest(ticker.getSymbol(), OrderType.BUY, OrderKind.LIMIT, quantity, below, null, currency), user);
                    case 4 -> orderService.placeOrder(new OrderRequest(ticker.getSymbol(), OrderType.SELL, OrderKind.STOP_LOSS, quantity, null, below, currency), user);
                    case 5 -> walletService.deposit(currency, amount, user);
                    case 6 -> portfolioService.withdraw(amount, user);
                    case 7 -> walletService.convert(new ConvertRequest(currency, currencies[random.nextInt(currencies.length)], amount), user);
                    case 8 -> {
                        List<OrderResponse> open = orderService.getOpenOrders(user);
                        if (!open.isEmpty()) orderService.cancelOrder(open.get(random.nextInt(open.size())).id(), user);
                    }
                    case 9 -> {
                        List<OrderResponse> open = orderService.getOpenOrders(user);
                        if (!open.isEmpty()) {
                            OrderResponse old = open.get(random.nextInt(open.size()));
                            orderService.replaceOrder(old.id(), new ReplaceOrderRequest(quantity, old.limitPrice(), old.stopPrice(), null), user);
                        }
                    }
                    default -> {
                        BigDecimal next = random.nextBoolean() ? above.add(new BigDecimal("0.0001")) : below.subtract(new BigDecimal("0.0001"));
                        if (next.signum() > 0) {
                            prices.put(ticker.getId(), next);
                            setPrice(ticker, next.toPlainString());
                            pendingOrderFiller.checkPendingOrders(ticker, next);
                        }
                    }
                }
                done++;
            } catch (InsufficientFundsException | InsufficientSharesException | InvalidRequestException refused) {
                // a refusal must leave the books as they were, so it is part of the test
            }
        }

        BooksCheckResponse result = books.check(user);
        assertThat(result.differences()).isEmpty();
        assertThat(historyMinusBalance(user)).isEqualByComparingTo("0"); // exactly, with no tolerance
        assertThat(done).isGreaterThan(100);
        assertThat(result.entriesChecked()).isGreaterThan(50);
    }

    @Test
    void theSharesHeldByATakeProfitAndItsStopLossAreCountedOnce() {
        User user = newUser("10000.00");
        Ticker ticker = newTicker("100.00");
        place(user, ticker, OrderType.BUY, OrderKind.MARKET, "5", null, null);
        orderService.placeOrder(new OrderRequest(ticker.getSymbol(), OrderType.SELL, OrderKind.LIMIT, new BigDecimal("5"),
                new BigDecimal("120"), null, null, null, null, new BigDecimal("90")), user);

        assertThat(orderService.getOpenOrders(user)).hasSize(2);
        assertThat(books.check(user).differences()).isEmpty();
    }

    @Test
    void aBalanceChangedBehindTheHistorysBackIsFoundAndNamed() {
        User user = newUser("10000.00");
        Ticker ticker = newTicker("100.00");
        place(user, ticker, OrderType.BUY, OrderKind.MARKET, "2", null, null);
        Long portfolioId = portfolioOf(user).getId();
        jdbc.update("update portfolio set cash_balance = cash_balance + 5 where id = ?", portfolioId);
        jdbc.update("update holdings set quantity = 3 where portfolio_id = ?", portfolioId);
        jdbc.update("update portfolio set reserved_cash = 1 where id = ?", portfolioId);

        BooksCheckResponse result = books.check(user);

        assertThat(result.balanced()).isFalse();
        assertThat(result.differences()).extracting(BooksCheckResponse.Difference::item).containsExactlyInAnyOrder(
                "USD balance", "USD balance held for orders", ticker.getSymbol() + " shares");
        BooksCheckResponse.Difference cash = result.differences().stream().filter(d -> d.item().equals("USD balance")).findFirst().orElseThrow();
        assertThat(cash.recorded()).isEqualByComparingTo("9804.00");
        assertThat(cash.expected()).isEqualByComparingTo("9799.00");
        assertThat(books.checkAll()).isPositive();
    }

    @Test
    void sharesThatVanishedAreFoundToo() {
        User user = newUser("10000.00");
        Ticker ticker = newTicker("100.00");
        place(user, ticker, OrderType.BUY, OrderKind.MARKET, "2", null, null);
        jdbc.update("delete from holdings where portfolio_id = ?", portfolioOf(user).getId());

        assertThat(books.check(user).differences()).singleElement()
                .satisfies(d -> assertThat(d.recorded()).isZero())
                .satisfies(d -> assertThat(d.expected()).isEqualByComparingTo("2"));
    }

    @Test
    void aWithdrawalIsMoneyOut() {
        User user = newUser("10000.00");
        TransactionResponse withdrawal = portfolioService.withdraw(new BigDecimal("250.00"), user);
        assertThat(withdrawal.amount()).isEqualByComparingTo("-250.00");
        assertThat(withdrawal.balanceAfter()).isEqualByComparingTo("9750.00");
    }

    @Test
    void amountsTheDatabaseCannotKeepAreRefused() {
        User user = newUser("10000.00");
        Ticker ticker = newTicker("100.00");
        BigDecimal tooFine = new BigDecimal("1.00001");
        assertThatThrownBy(() -> portfolioService.deposit(tooFine, user)).isInstanceOf(InvalidRequestException.class).hasMessageContaining("4 decimal places");
        assertThatThrownBy(() -> walletService.withdraw(SupportedCurrency.USD, tooFine, user)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> place(user, ticker, OrderType.BUY, OrderKind.MARKET, "0.00001", null, null)).isInstanceOf(InvalidRequestException.class);
        portfolioService.deposit(new BigDecimal("1.10000000"), user); // extra zeros are fine
    }
}
