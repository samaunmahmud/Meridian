package com.meridian.backend;

import com.meridian.backend.dto.OrderRequest;
import com.meridian.backend.dto.SettlementResponse;
import com.meridian.backend.dto.SettlementResponse.CurrencyCash;
import com.meridian.backend.market.MarketCalendar;
import com.meridian.backend.model.AssetType;
import com.meridian.backend.model.OrderKind;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.model.User;
import com.meridian.backend.service.PortfolioService;
import com.meridian.backend.service.SettlementService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The settlement report against the real order and transaction tables. The arithmetic itself is held to the
 * worked example in {@link com.meridian.backend.settlement.SettlementFixtureTest}; these tests check that the
 * right rows reach it and that the figures it returns still describe the account Meridian actually holds.
 */
class SettlementTest extends IntegrationTestBase {

    @Autowired SettlementService settlementService;
    @Autowired PortfolioService portfolioService;
    @Autowired MarketCalendar marketCalendar;

    @Test
    void anAccountThatHasNeverTradedHasNothingOutstanding() {
        User user = newUser("1000.00");
        SettlementResponse report = settlementService.report(user);

        assertThat(report.pending()).isEmpty();
        assertThat(report.violations()).isEmpty();
        assertThat(report.restrictedUntil()).isNull();
        assertThat(report.asOf()).isEqualTo(marketCalendar.dayOf(Instant.now()));
        // The deposit that opened the account is settled cash: it is nobody's proceeds.
        assertThat(total(report, "USD")).isEqualByComparingTo("1000.00");
    }

    @Test
    void aUserWithNoPortfolioGetsAnEmptyReportRatherThanAnError() {
        User user = userRepository.save(new User(UUID.randomUUID() + "@test.io", "not-a-real-hash"));
        SettlementResponse report = settlementService.report(user);

        assertThat(report.currencies()).isEmpty();
        assertThat(report.pending()).isEmpty();
        assertThat(report.violationsInYear()).isZero();
    }

    @Test
    void aSaleLeavesMoneyOutstandingUntilItsSettlementDay() {
        User user = newUser("10000.00");
        Ticker stock = newTicker("100.00");
        buy(user, stock, "10");
        sell(user, stock, "10");

        SettlementResponse report = settlementService.report(user);

        // The sale was filled today, so its proceeds have not settled yet.
        assertThat(report.pending()).singleElement().satisfies(pending -> {
            assertThat(pending.symbol()).isEqualTo(stock.getSymbol());
            assertThat(pending.settlementDate()).isAfter(report.asOf());
            assertThat(pending.amount()).isEqualByComparingTo("1000.0000");
        });
        CurrencyCash usd = cash(report, "USD");
        assertThat(usd.unsettled()).isEqualByComparingTo("1000.0000");
    }

    @Test
    void theSettledAndUnsettledSplitAddsUpToTheBalanceMeridianHolds() {
        // Settlement is a reading of the same money, not a second pot of it: whatever the split, the two
        // together have to come to the cash the account actually shows.
        User user = newUser("10000.00");
        Ticker stock = newTicker("100.00");
        buy(user, stock, "20");
        sell(user, stock, "5");
        buy(user, stock, "3");

        SettlementResponse report = settlementService.report(user);
        BigDecimal held = portfolioRepository.findByUserId(user.getId()).orElseThrow().getCashBalance();

        assertThat(total(report, "USD")).isEqualByComparingTo(held);
    }

    @Test
    void cryptoNeverLeavesAnythingOutstandingBecauseItSettlesOnConfirmation() {
        User user = newUser("10000.00");
        Ticker coin = newCryptoTicker("500.00");
        buy(user, coin, "4");
        sell(user, coin, "4");

        SettlementResponse report = settlementService.report(user);

        assertThat(report.pending()).isEmpty();
        assertThat(report.violations()).isEmpty();
        assertThat(cash(report, "USD").unsettled()).isEqualByComparingTo("0");
    }

    @Test
    void sellingSharesBoughtWithMoneyThatHadNotArrivedIsReportedAsAViolation() {
        User user = newUser("1000.00");
        Ticker first = newTicker("100.00");
        Ticker second = newTicker("100.00");
        buy(user, first, "9");     // spends almost all the settled cash
        sell(user, first, "9");    // proceeds will not arrive until tomorrow
        buy(user, second, "8");    // so this leans on money still on its way
        sell(user, second, "8");   // and this closes it before the money lands

        SettlementResponse report = settlementService.report(user);

        assertThat(report.violations()).isNotEmpty();
        assertThat(report.violations().get(0).symbol()).isEqualTo(second.getSymbol());
        assertThat(report.violations().get(0).fundsSettleOn()).isAfter(report.asOf());
        assertThat(report.violations().get(0).withinYear()).isTrue();
        assertThat(report.violationsInYear()).isEqualTo(report.violations().size());
    }

    private CurrencyCash cash(SettlementResponse report, String currency) {
        return report.currencies().stream().filter(c -> c.currency().equals(currency)).findFirst().orElseThrow();
    }

    private BigDecimal total(SettlementResponse report, String currency) {
        return cash(report, currency).total();
    }

    private Ticker newCryptoTicker(String price) {
        String symbol = "C" + UUID.randomUUID().toString().replace("-", "").substring(0, 7).toUpperCase();
        Ticker ticker = tickerRepository.save(new Ticker(symbol, "Coin " + symbol, "TEST", AssetType.CRYPTO));
        setPrice(ticker, price);
        return ticker;
    }

    private void buy(User user, Ticker ticker, String quantity) {
        portfolioService.placeOrder(new OrderRequest(ticker.getSymbol(), OrderType.BUY, OrderKind.MARKET,
                new BigDecimal(quantity), null, null), user);
    }

    private void sell(User user, Ticker ticker, String quantity) {
        portfolioService.placeOrder(new OrderRequest(ticker.getSymbol(), OrderType.SELL, OrderKind.MARKET,
                new BigDecimal(quantity), null, null), user);
    }
}
