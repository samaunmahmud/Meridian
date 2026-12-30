package com.meridian.backend.settlement;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CashLedgerTest {

    private static final String USD = "USD";

    private static CashLedger.Fill buy(long id, String symbol, String amount, LocalDate trade, LocalDate settles) {
        return new CashLedger.Fill(id, symbol, true, BigDecimal.ONE, new BigDecimal(amount), USD, trade, settles);
    }

    private static CashLedger.Fill sell(long id, String symbol, String amount, LocalDate trade, LocalDate settles) {
        return new CashLedger.Fill(id, symbol, false, BigDecimal.ONE, new BigDecimal(amount), USD, trade, settles);
    }

    private static Map<String, BigDecimal> cash(String amount) {
        return Map.of(USD, new BigDecimal(amount));
    }

    @Test
    void proceedsAreNotCashUntilTheySettle() {
        LocalDate monday = LocalDate.of(2026, 1, 5);
        CashLedger.Report report = CashLedger.replay(cash("0"),
                List.of(buy(1, "ACME", "0", monday, monday),
                        sell(2, "ACME", "500", monday, monday.plusDays(1))),
                monday);

        assertThat(report.settled().getOrDefault(USD, BigDecimal.ZERO)).isEqualByComparingTo("0");
        assertThat(report.unsettled().get(USD)).isEqualByComparingTo("500");
        assertThat(report.pending()).singleElement()
                .satisfies(p -> assertThat(p.settlementDate()).isEqualTo(monday.plusDays(1)));
    }

    @Test
    void theSameProceedsAreCashOnceTheSettlementDateArrives() {
        LocalDate monday = LocalDate.of(2026, 1, 5);
        CashLedger.Report report = CashLedger.replay(cash("0"),
                List.of(sell(1, "ACME", "500", monday, monday.plusDays(1))),
                monday.plusDays(1));

        assertThat(report.settled().get(USD)).isEqualByComparingTo("500");
        assertThat(report.unsettled()).isEmpty();
        assertThat(report.pending()).isEmpty();
    }

    @Test
    void sellingAPositionBoughtWithMoneyThatHasNotArrivedIsAGoodFaithViolation() {
        LocalDate monday = LocalDate.of(2026, 1, 5);
        LocalDate tuesday = monday.plusDays(1);
        CashLedger.Report report = CashLedger.replay(cash("0"),
                List.of(sell(1, "ACME", "1000", monday, tuesday),      // proceeds arrive Tuesday
                        buy(2, "BRIK", "900", monday, tuesday),        // spent on Monday, so unsettled
                        sell(3, "BRIK", "950", monday, tuesday)),      // closed before the money arrived
                tuesday);

        assertThat(report.violations()).singleElement().satisfies(v -> {
            assertThat(v.sellOrderId()).isEqualTo(3);
            assertThat(v.buyOrderId()).isEqualTo(2);
            assertThat(v.symbol()).isEqualTo("BRIK");
            assertThat(v.fundsSettleOn()).isEqualTo(tuesday);
            assertThat(v.unsettledUsed()).isEqualByComparingTo("900");
        });
    }

    @Test
    void waitingForTheMoneyToArriveBeforeSellingIsNotAViolation() {
        LocalDate monday = LocalDate.of(2026, 1, 5);
        LocalDate tuesday = monday.plusDays(1);
        CashLedger.Report report = CashLedger.replay(cash("0"),
                List.of(sell(1, "ACME", "1000", monday, tuesday),
                        buy(2, "BRIK", "900", monday, tuesday),
                        sell(3, "BRIK", "950", tuesday, tuesday.plusDays(1))),
                tuesday);

        assertThat(report.violations()).isEmpty();
    }

    @Test
    void buyingWithSettledCashAndSellingTheSameDayIsNotAViolation() {
        // A cash account may trade settled cash as often as it likes; it is only unsettled money that binds.
        LocalDate monday = LocalDate.of(2026, 1, 5);
        CashLedger.Report report = CashLedger.replay(cash("1000"),
                List.of(buy(1, "ACME", "900", monday, monday.plusDays(1)),
                        sell(2, "ACME", "950", monday, monday.plusDays(1))),
                monday);

        assertThat(report.violations()).isEmpty();
    }

    @Test
    void settledCashIsSpentBeforeMoneyStillOnItsWay() {
        // Funding a buy the way that does the account the most good: only the shortfall is unsettled.
        LocalDate monday = LocalDate.of(2026, 1, 5);
        LocalDate tuesday = monday.plusDays(1);
        CashLedger.Report report = CashLedger.replay(cash("400"),
                List.of(sell(1, "ACME", "1000", monday, tuesday),
                        buy(2, "BRIK", "900", monday, tuesday),
                        sell(3, "BRIK", "950", monday, tuesday)),
                monday);

        assertThat(report.violations()).singleElement()
                .satisfies(v -> assertThat(v.unsettledUsed()).isEqualByComparingTo("500"));
    }

    @Test
    void cryptoSettlesTheSameDaySoItNeverLeavesMoneyOutstanding() {
        LocalDate saturday = LocalDate.of(2026, 1, 3);
        CashLedger.Report report = CashLedger.replay(cash("1000"),
                List.of(buy(1, "COIN-X", "900", saturday, saturday),
                        sell(2, "COIN-X", "950", saturday, saturday)),
                saturday);

        assertThat(report.settled().get(USD)).isEqualByComparingTo("1050");
        assertThat(report.unsettled()).isEmpty();
        assertThat(report.violations()).isEmpty();
    }

    @Test
    void aSellOrderIsOneViolationHoweverManyLotsItEatsThrough() {
        LocalDate monday = LocalDate.of(2026, 1, 5);
        LocalDate tuesday = monday.plusDays(1);
        CashLedger.Fill firstLot = new CashLedger.Fill(2, "BRIK", true, new BigDecimal("5"),
                new BigDecimal("500"), USD, monday, tuesday);
        CashLedger.Fill secondLot = new CashLedger.Fill(3, "BRIK", true, new BigDecimal("5"),
                new BigDecimal("500"), USD, monday, tuesday);
        CashLedger.Fill sellBoth = new CashLedger.Fill(4, "BRIK", false, new BigDecimal("10"),
                new BigDecimal("1050"), USD, monday, tuesday);

        CashLedger.Report report = CashLedger.replay(cash("0"),
                List.of(sell(1, "ACME", "1000", monday, tuesday), firstLot, secondLot, sellBoth), tuesday);

        assertThat(report.violations()).hasSize(1);
        assertThat(report.violations().get(0).sellOrderId()).isEqualTo(4);
    }

    @Test
    void theThirdViolationInsideAYearRestrictsTheAccountForNinetyDays() {
        List<CashLedger.Violation> three = List.of(
                violation(1, LocalDate.of(2026, 1, 5)),
                violation(2, LocalDate.of(2026, 3, 9)),
                violation(3, LocalDate.of(2026, 6, 1)));

        // Ninety days from the third, not from the first.
        assertThat(CashLedger.restrictedUntil(three, LocalDate.of(2026, 6, 2)))
                .isEqualTo(LocalDate.of(2026, 8, 30));
        // Two is not enough.
        assertThat(CashLedger.restrictedUntil(three.subList(0, 2), LocalDate.of(2026, 3, 10))).isNull();
        // And the restriction lifts once the ninety days are up.
        assertThat(CashLedger.restrictedUntil(three, LocalDate.of(2026, 8, 30))).isNull();
    }

    @Test
    void violationsOlderThanTheRollingYearDoNotCountTowardsTheThird() {
        List<CashLedger.Violation> spread = List.of(
                violation(1, LocalDate.of(2025, 1, 6)),
                violation(2, LocalDate.of(2026, 3, 9)),
                violation(3, LocalDate.of(2026, 6, 1)));

        // The first is more than twelve months before the third, so only two are live.
        assertThat(CashLedger.restrictedUntil(spread, LocalDate.of(2026, 6, 2))).isNull();
    }

    @Test
    void theRollingWindowCountsViolationsFromTheDayItOpens() {
        CashLedger.Report report = new CashLedger.Report(Map.of(), Map.of(), List.of(),
                List.of(violation(1, LocalDate.of(2025, 6, 1)), violation(2, LocalDate.of(2026, 5, 1))), null);

        assertThat(report.violationsInWindow(LocalDate.of(2026, 6, 1))).hasSize(1);
        assertThat(report.violationsInWindow(LocalDate.of(2026, 5, 1))).hasSize(2);
    }

    private static CashLedger.Violation violation(long id, LocalDate tradeDate) {
        return new CashLedger.Violation(id, id - 1, "ACME", USD, tradeDate, tradeDate.plusDays(1), BigDecimal.TEN);
    }
}
