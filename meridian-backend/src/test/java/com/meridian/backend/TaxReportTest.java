package com.meridian.backend;

import com.meridian.backend.dto.OrderRequest;
import com.meridian.backend.dto.OrderResponse;
import com.meridian.backend.dto.TaxReportResponse;
import com.meridian.backend.dto.TaxReportResponse.Sale;
import com.meridian.backend.exception.InvalidRequestException;
import com.meridian.backend.model.FxRate;
import com.meridian.backend.model.Order;
import com.meridian.backend.model.OrderKind;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.model.SupportedCurrency;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.model.User;
import com.meridian.backend.service.OrderService;
import com.meridian.backend.service.PendingOrderFiller;
import com.meridian.backend.service.TaxReportService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The report as the app gives it: real orders, exchange rates and dates. The matching rules are in CapitalGainsTest. */
class TaxReportTest extends IntegrationTestBase {

    private static final ZoneId UK = ZoneId.of("Europe/London");

    @Autowired TaxReportService tax;
    @Autowired OrderService orderService;
    @Autowired PendingOrderFiller pendingOrderFiller;
    @Autowired JdbcTemplate jdbc;

    private OrderResponse trade(User user, Ticker ticker, OrderType type, String quantity) {
        return orderService.placeOrder(new OrderRequest(ticker.getSymbol(), type, OrderKind.MARKET, new BigDecimal(quantity), null, null), user);
    }

    private void moveTo(OrderResponse order, Instant at) {
        Order stored = orderRepository.findById(order.id()).orElseThrow();
        stored.setExecutedAt(at);
        orderRepository.save(stored);
    }

    private static String yearOf(LocalDate date) {
        int start = date.isBefore(LocalDate.of(date.getYear(), 4, 6)) ? date.getYear() - 1 : date.getYear();
        return "%d-%02d".formatted(start, (start + 1) % 100);
    }

    @Test
    void anAccountThatNeverSoldHasNothingToReport() {
        TaxReportResponse report = tax.report(newUser("10000.00"), null);
        assertThat(report.sales()).isEmpty();
        assertThat(report.buyBacks()).isEmpty();
        assertThat(report.net()).isZero();
        assertThat(report.years()).containsExactly(yearOf(LocalDate.now(UK)));
    }

    @Test
    void eachTradeIsTurnedIntoPoundsAtItsOwnRate() {
        User user = newUser("10000.00");
        Ticker ticker = newTicker("100.00");
        setFxRate(SupportedCurrency.GBP, "1.25");
        OrderResponse bought = trade(user, ticker, OrderType.BUY, "10"); // $1,000 + $2.50 = £802.00
        moveTo(bought, Instant.now().minus(400, ChronoUnit.DAYS));
        setFxRate(SupportedCurrency.GBP, "1.60");
        trade(user, ticker, OrderType.SELL, "10"); // $1,000 - $2.50 = £625.00 - £1.56

        TaxReportResponse report = tax.report(user, null);

        // The price in dollars never moved; the loss is the pound's rise.
        Sale sale = report.sales().getFirst();
        assertThat(sale.proceeds()).isEqualByComparingTo("625.00");
        assertThat(sale.costs()).isEqualByComparingTo("803.56");
        assertThat(sale.gain()).isEqualByComparingTo("-178.56");
        assertThat(report.losses()).isEqualByComparingTo("178.56");
        assertThat(report.gains()).isZero();
        assertThat(report.estimatedRates()).isZero();
        assertThat(report.buyBacks()).singleElement().satisfies(b -> {
            assertThat(b.symbol()).isEqualTo(ticker.getSymbol());
            assertThat(b.quantity()).isEqualByComparingTo("10");
            assertThat(b.until()).isEqualTo(sale.date().plusDays(30));
        });
    }

    @Test
    void theAllowanceComesOffBeforeTheTax() {
        User user = newUser("100000.00");
        Ticker ticker = newTicker("100.00");
        setFxRate(SupportedCurrency.GBP, "1.00");
        moveTo(trade(user, ticker, OrderType.BUY, "100"), Instant.now().minus(400, ChronoUnit.DAYS)); // 10,000 + 25
        setPrice(ticker, "150.00");
        trade(user, ticker, OrderType.SELL, "100"); // 15,000 - 37.50

        TaxReportResponse report = tax.report(user, null);

        assertThat(report.net()).isEqualByComparingTo("4937.50");
        if (report.allowance() == null) { // from April 2027 until that year's rates are added to TaxYear
            assertThat(report.taxable()).isNull();
            assertThat(report.basicTax()).isNull();
            return;
        }
        assertThat(report.taxable()).isEqualByComparingTo("1937.50");
        assertThat(report.basicTax()).isEqualByComparingTo("348.75");
        assertThat(report.higherTax()).isEqualByComparingTo("465.00");
    }

    @Test
    void aSaleNearMidnightBelongsToTheUkDayAndYear() {
        User user = newUser("10000.00");
        Ticker ticker = newTicker("100.00");
        setFxRate(SupportedCurrency.GBP, "1.25");
        moveTo(trade(user, ticker, OrderType.BUY, "2"), Instant.parse("2026-01-10T15:00:00Z"));
        // 23:30 UTC on 5 April is already 00:30 on 6 April in London: the new tax year.
        moveTo(trade(user, ticker, OrderType.SELL, "1"), Instant.parse("2026-04-05T23:30:00Z"));
        moveTo(trade(user, ticker, OrderType.SELL, "1"), Instant.parse("2026-04-05T22:30:00Z"));

        assertThat(tax.report(user, "2025-26").sales()).singleElement().satisfies(s -> assertThat(s.date()).isEqualTo("2026-04-05"));
        assertThat(tax.report(user, "2026-27").sales()).singleElement().satisfies(s -> assertThat(s.date()).isEqualTo("2026-04-06"));
        assertThat(tax.report(user, "2025-26").years()).endsWith("2026-27", "2025-26");
        assertThatThrownBy(() -> tax.report(user, "2024-25")).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> tax.report(user, "last year")).isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void ordersWithoutARateUseTheLatestAndAreCounted() {
        User user = newUser("10000.00");
        Ticker ticker = newTicker("100.00");
        setFxRate(SupportedCurrency.GBP, "1.25");
        OrderResponse bought = trade(user, ticker, OrderType.BUY, "1");
        jdbc.update("update orders set usd_per_gbp = null where id = ?", bought.id());
        setFxRate(SupportedCurrency.GBP, "2.00");
        trade(user, ticker, OrderType.SELL, "1");

        TaxReportResponse report = tax.report(user, null);
        assertThat(report.estimatedRates()).isEqualTo(1);
        assertThat(report.sales().getFirst().proceeds()).isEqualByComparingTo("50.00");
        assertThat(report.sales().getFirst().matches().getFirst().cost()).isEqualByComparingTo("50.50");
        assertThat(report.sales().getFirst().matches().getFirst().rule()).isEqualTo("SAME_DAY");
    }

    @Test
    void anOldRateIsNotWrittenDownAndNeverStopsATradeInDollars() {
        User user = newUser("10000.00");
        Ticker ticker = newTicker("100.00");
        setFxRate(SupportedCurrency.GBP, "1.25");
        FxRate old = fxRateRepository.findByBaseCurrencyAndQuoteCurrency(SupportedCurrency.GBP, SupportedCurrency.USD).orElseThrow();
        old.setUpdatedAt(Instant.now().minus(2, ChronoUnit.DAYS));
        fxRateRepository.save(old);

        OrderResponse bought = trade(user, ticker, OrderType.BUY, "1");
        assertThat(orderRepository.findById(bought.id()).orElseThrow().getUsdPerGbp()).isNull();
    }

    @Test
    void anOrderThatFillsLaterKeepsTheRateOfTheDayItFilled() {
        User user = newUser("10000.00");
        Ticker ticker = newTicker("100.00");
        setFxRate(SupportedCurrency.GBP, "1.25");
        OrderResponse waiting = orderService.placeOrder(new OrderRequest(ticker.getSymbol(), OrderType.BUY, OrderKind.LIMIT,
                BigDecimal.ONE, new BigDecimal("90"), null), user);
        assertThat(orderRepository.findById(waiting.id()).orElseThrow().getUsdPerGbp()).isNull();
        setFxRate(SupportedCurrency.GBP, "1.31");
        setPrice(ticker, "89.00");
        pendingOrderFiller.checkPendingOrders(ticker, new BigDecimal("89.00"));
        assertThat(orderRepository.findById(waiting.id()).orElseThrow().getUsdPerGbp()).isEqualByComparingTo("1.31");
    }
}
