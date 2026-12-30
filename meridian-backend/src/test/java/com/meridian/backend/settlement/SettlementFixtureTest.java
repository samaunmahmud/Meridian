package com.meridian.backend.settlement;

import com.meridian.backend.SettlementFixture;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Holds the settlement arithmetic to the worked example in `docs/settlement/`, whose figures come from
 * `tools/settlement_reference.py` rather than from this code: numpy's business-day arithmetic over an
 * explicitly listed exchange calendar, and the ledger rules written out a second time. CI reruns that script
 * on every push, so if the two ever part company the build says which one moved.
 */
class SettlementFixtureTest {

    private static final Properties EXPECTED = SettlementFixture.expected();

    @Test
    void everyTradeSettlesOnTheDayTheReferenceSays() {
        List<CashLedger.Fill> fills = SettlementFixture.fills();
        int checked = 0;
        for (CashLedger.Fill fill : fills) {
            String expected = EXPECTED.getProperty("settles." + fill.orderId());
            if (expected == null) continue; // the pre-held lots, which have no settlement of their own
            assertThat(fill.settlementDate())
                    .describedAs("order %d settles", fill.orderId())
                    .isEqualTo(LocalDate.parse(expected));
            checked++;
        }
        assertThat(checked).isEqualTo(17);
    }

    @Test
    void theAccountReadsTheSameWayAsTheReferenceWhileItIsRestricted() {
        assertReportMatches("restricted");
    }

    @Test
    void andTheSameWayYearsLaterWhenAlmostEverythingHasSettled() {
        assertReportMatches("later");
    }

    @Test
    void theThirdViolationRestrictsTheAccountAndTheRestrictionLaterLifts() {
        // Stated separately from the bulk comparison because it is the consequence that matters to a user:
        // three violations inside a year, and the account must pay cash up front for ninety days.
        CashLedger.Report whileRestricted = replay(LocalDate.parse(EXPECTED.getProperty("restricted.asOf")));
        assertThat(whileRestricted.violations()).hasSize(3);
        assertThat(whileRestricted.restrictedUntil()).isEqualTo(LocalDate.of(2025, 1, 8));

        CashLedger.Report later = replay(LocalDate.parse(EXPECTED.getProperty("later.asOf")));
        assertThat(later.violations()).hasSize(3);
        assertThat(later.restrictedUntil()).isNull();
        assertThat(later.violationsInWindow(LocalDate.of(2027, 10, 13))).isEmpty();
    }

    @Test
    void theTwoCycleChangesShowUpAsTradeDatesThatLandOnTheSameSettlementDay() {
        Map<Long, LocalDate> settles = SettlementFixture.fills().stream()
                .collect(java.util.stream.Collectors.toMap(CashLedger.Fill::orderId,
                        CashLedger.Fill::settlementDate, (a, b) -> a));

        // Orders 15 and 16 are three days apart across the UK and EU move to T+1, and settle together.
        assertThat(settles.get(15L)).isEqualTo(LocalDate.of(2027, 10, 12));
        assertThat(settles.get(16L)).isEqualTo(settles.get(15L));
        // Order 1 is a T+2 trade over Memorial Day weekend; order 2 the next day, still T+2.
        assertThat(settles.get(1L)).isEqualTo(LocalDate.of(2024, 5, 28));
        assertThat(settles.get(2L)).isEqualTo(LocalDate.of(2024, 5, 29));
    }

    private static CashLedger.Report replay(LocalDate asOf) {
        return CashLedger.replay(SettlementFixture.opening(), SettlementFixture.fills(), asOf);
    }

    private static void assertReportMatches(String label) {
        LocalDate asOf = LocalDate.parse(EXPECTED.getProperty(label + ".asOf"));
        CashLedger.Report report = replay(asOf);

        TreeSet<String> currencies = new TreeSet<>(report.settled().keySet());
        currencies.addAll(report.unsettled().keySet());
        for (String currency : currencies) {
            assertThat(report.settled().getOrDefault(currency, BigDecimal.ZERO))
                    .describedAs("%s settled %s", label, currency)
                    .isEqualByComparingTo(EXPECTED.getProperty(label + ".settled." + currency));
            assertThat(report.unsettled().getOrDefault(currency, BigDecimal.ZERO))
                    .describedAs("%s unsettled %s", label, currency)
                    .isEqualByComparingTo(EXPECTED.getProperty(label + ".unsettled." + currency));
        }

        assertThat(report.pending()).describedAs("%s pending", label)
                .hasSize(Integer.parseInt(EXPECTED.getProperty(label + ".pending.count")));
        for (int i = 0; i < report.pending().size(); i++) {
            CashLedger.Pending pending = report.pending().get(i);
            String key = label + ".pending." + i;
            assertThat(pending.orderId()).isEqualTo(Long.parseLong(EXPECTED.getProperty(key + ".orderId")));
            assertThat(pending.amount()).isEqualByComparingTo(EXPECTED.getProperty(key + ".amount"));
            assertThat(pending.settlementDate()).isEqualTo(LocalDate.parse(EXPECTED.getProperty(key + ".settles")));
        }

        assertThat(report.violations()).describedAs("%s violations", label)
                .hasSize(Integer.parseInt(EXPECTED.getProperty(label + ".violations.count")));
        for (int i = 0; i < report.violations().size(); i++) {
            CashLedger.Violation violation = report.violations().get(i);
            String key = label + ".violations." + i;
            assertThat(violation.sellOrderId()).isEqualTo(Long.parseLong(EXPECTED.getProperty(key + ".sellOrderId")));
            assertThat(violation.buyOrderId()).isEqualTo(Long.parseLong(EXPECTED.getProperty(key + ".buyOrderId")));
            assertThat(violation.symbol()).isEqualTo(EXPECTED.getProperty(key + ".symbol"));
            assertThat(violation.tradeDate()).isEqualTo(LocalDate.parse(EXPECTED.getProperty(key + ".tradeDate")));
            assertThat(violation.fundsSettleOn())
                    .isEqualTo(LocalDate.parse(EXPECTED.getProperty(key + ".fundsSettleOn")));
            assertThat(violation.unsettledUsed()).isEqualByComparingTo(EXPECTED.getProperty(key + ".unsettledUsed"));
        }

        String restricted = EXPECTED.getProperty(label + ".restrictedUntil");
        if ("none".equals(restricted)) {
            assertThat(report.restrictedUntil()).isNull();
        } else {
            assertThat(report.restrictedUntil()).isEqualTo(LocalDate.parse(restricted));
        }
    }
}
