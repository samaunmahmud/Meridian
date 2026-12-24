package com.meridian.backend.service.performance;

import com.meridian.backend.service.performance.Returns.Flow;
import com.meridian.backend.service.performance.Returns.MoneyWeighted;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * Every figure here was checked against an independent implementation before it was written down:
 * scipy's brentq run over a present-value function written from the definition, never against this
 * code's own output. Where a closed form exists it is checked against that too.
 */
class ReturnsTest {

    private static final double EXACT = 1e-12;

    private static Flow in(String day, double amount) {
        return new Flow(LocalDate.parse(day), amount);
    }

    @Test
    void oneDepositGrowingToOneAndAHalfTimesOverFiveYearsAnnualisesCorrectly() {
        MoneyWeighted result = Returns.moneyWeighted(List.of(in("2020-01-01", 10_000)), 15_000, LocalDate.parse("2025-01-01"));

        // Closed form: 1.5 ^ (365 / 1827) - 1. scipy agrees to 12 d.p.
        assertThat(result.rate()).isCloseTo(0.084375504980, within(EXACT));
        assertThat(result.unique()).isTrue();
        assertThat(result.available()).isTrue();
        assertThat(result.profit()).isEqualTo(5_000.0);
    }

    @Test
    void payingInEveryMonthIsRatedOnWhenEachPaymentWentIn() {
        List<Flow> monthly = new ArrayList<>();
        for (int month = 0; month < 36; month++) {
            monthly.add(new Flow(LocalDate.parse("2022-01-15").plusMonths(month), 500));
        }

        MoneyWeighted result = Returns.moneyWeighted(monthly, 21_000, LocalDate.parse("2025-01-15"));

        assertThat(result.rate()).isCloseTo(0.102320549704, within(EXACT));
        assertThat(result.paidIn()).isEqualTo(18_000.0);
        assertThat(result.profit()).isEqualTo(3_000.0);
    }

    @Test
    void takingMoneyOutAndPayingMoreInIsHandled() {
        List<Flow> flows = List.of(in("2021-03-01", 20_000), in("2022-06-15", -5_000), in("2023-01-10", 3_000));

        MoneyWeighted result = Returns.moneyWeighted(flows, 24_000, LocalDate.parse("2025-06-30"));

        assertThat(result.rate()).isCloseTo(0.067796647661, within(EXACT));
        assertThat(result.takenOut()).isEqualTo(5_000.0);
        assertThat(result.profit()).isEqualTo(6_000.0);
    }

    @Test
    void whenTheFlowsChangeSignMoreThanOnceTheAnswerIsFlaggedAsPossiblyNotTheOnlyOne() {
        // Withdrawing and then paying in again means the equation can have several roots. The rate
        // returned is still a root; what is not claimed is that it is the only one.
        List<Flow> flows = List.of(in("2021-03-01", 20_000), in("2022-06-15", -5_000), in("2023-01-10", 3_000));
        assertThat(Returns.moneyWeighted(flows, 24_000, LocalDate.parse("2025-06-30")).unique()).isFalse();

        // Only ever paying in gives exactly one sign change, so the root is unique.
        assertThat(Returns.moneyWeighted(List.of(in("2021-03-01", 20_000), in("2022-06-15", 5_000)),
                24_000, LocalDate.parse("2025-06-30")).unique()).isTrue();
    }

    @Test
    void aLossComesOutNegative() {
        MoneyWeighted result = Returns.moneyWeighted(List.of(in("2022-01-01", 10_000)), 6_000, LocalDate.parse("2024-01-01"));

        assertThat(result.rate()).isCloseTo(-0.225403330759, within(EXACT));
        assertThat(result.profit()).isEqualTo(-4_000.0);
    }

    @Test
    void aRateIsReportedAsUnavailableRatherThanGuessedWhenThereIsNone() {
        // Nothing was ever paid in: there is no rate at which nothing compounds into something.
        assertThat(Returns.moneyWeighted(List.of(), 5_000, LocalDate.parse("2025-01-01")).available()).isFalse();

        // Wiped out entirely: -100% is outside the searched range and is not approximated.
        assertThat(Returns.moneyWeighted(List.of(in("2020-01-01", 10_000)), 0, LocalDate.parse("2025-01-01")).available())
                .isFalse();

        // Everything on one day: no length of time for a rate to apply over.
        assertThat(Returns.moneyWeighted(List.of(in("2025-01-01", 10_000)), 11_000, LocalDate.parse("2025-01-01")).available())
                .isFalse();
    }

    @Test
    void profitIsStillReportedWhenNoRateCanBe() {
        // The rate is the thing that can fail to exist. What was made is always arithmetic.
        MoneyWeighted wipedOut = Returns.moneyWeighted(List.of(in("2020-01-01", 10_000)), 0, LocalDate.parse("2025-01-01"));

        assertThat(wipedOut.available()).isFalse();
        assertThat(wipedOut.profit()).isEqualTo(-10_000.0);
        assertThat(wipedOut.paidIn()).isEqualTo(10_000.0);
    }

    @Test
    void moneyMovedAfterTheEndOfTheWindowIsIgnored() {
        List<Flow> flows = List.of(in("2020-01-01", 10_000), in("2026-01-01", 999_999));

        assertThat(Returns.moneyWeighted(flows, 15_000, LocalDate.parse("2025-01-01")).rate())
                .isCloseTo(0.084375504980, within(EXACT));
    }

    // ---- the counterfactual ----

    /** 100 rising to 200 over three years, with dips on the way. */
    private static Returns.Prices risingMarket() {
        TreeMap<LocalDate, Double> prices = new TreeMap<>();
        LocalDate start = LocalDate.parse("2022-01-03");
        double[] monthly = {100, 104, 98, 92, 88, 95, 101, 107, 103, 110, 118, 115,
                120, 126, 131, 128, 135, 140, 138, 145, 150, 147, 155, 160,
                158, 163, 170, 166, 172, 178, 175, 182, 190, 186, 195, 200};
        for (int month = 0; month < monthly.length; month++) {
            prices.put(start.plusMonths(month), monthly[month]);
        }
        return day -> {
            var entry = prices.floorEntry(day);
            return entry == null ? Double.NaN : entry.getValue();
        };
    }

    @Test
    void theSameMoneyOnTheSameDaysIsPutIntoTheBenchmarkInstead() {
        List<Flow> flows = new ArrayList<>();
        for (int month = 0; month < 36; month += 3) {
            flows.add(new Flow(LocalDate.parse("2022-01-03").plusMonths(month).plusDays(5), 1_000));
        }
        flows.add(in("2023-08-20", -2_000));

        Returns.Matched matched = Returns.matched(flows, risingMarket(), LocalDate.parse("2025-01-03"));

        // All three agree to 12 d.p. with a Python implementation written from the definition.
        assertThat(matched.units()).isCloseTo(79.707132302297, within(EXACT));
        assertThat(matched.endValue()).isCloseTo(15941.426460459474, within(EXACT));
        assertThat(matched.rate().rate()).isCloseTo(0.300046155875, within(EXACT));
        assertThat(matched.missed()).isZero();
    }

    @Test
    void takingOutMoreThanTheBenchmarkHoldsSellsDownToNothingRatherThanGoingShort() {
        // The investor took out money their own portfolio had. A benchmark left owing units is not
        // something anybody could have done, so it sells to zero and stops.
        List<Flow> flows = List.of(in("2022-01-08", 1_000), in("2022-07-08", -50_000));

        Returns.Matched matched = Returns.matched(flows, risingMarket(), LocalDate.parse("2025-01-03"));

        assertThat(matched.units()).isZero();
        assertThat(matched.endValue()).isZero();
    }

    @Test
    void moneyFromBeforeThePriceRecordIsCountedAsMissedRatherThanInvented() {
        List<Flow> flows = List.of(in("2019-01-01", 1_000), in("2022-01-08", 1_000));

        Returns.Matched matched = Returns.matched(flows, risingMarket(), LocalDate.parse("2025-01-03"));

        assertThat(matched.missed()).isEqualTo(1);
        assertThat(matched.units()).isCloseTo(10.0, within(EXACT));
    }

    @Test
    void aFlowOnADayTheMarketWasShutBuysAtTheLastPriceBeforeIt() {
        // 2022-01-08 is a Saturday. The last price on or before it is January's 100.
        Returns.Matched weekend = Returns.matched(List.of(in("2022-01-08", 1_000)), risingMarket(), LocalDate.parse("2022-02-03"));

        assertThat(weekend.units()).isCloseTo(10.0, within(EXACT));
        assertThat(weekend.endValue()).isCloseTo(1_040.0, within(EXACT));
    }

    // ---- the approximation brokerages report ----

    @Test
    void modifiedDietzWeightsEachFlowByHowLongItWasThere() {
        double result = Returns.modifiedDietz(100_000, 125_000,
                List.of(in("2024-04-01", 10_000), in("2024-09-01", -5_000)),
                LocalDate.parse("2024-01-01"), LocalDate.parse("2024-12-31"));

        assertThat(result).isCloseTo(0.188947845218, within(EXACT));
    }

    @Test
    void modifiedDietzIsUnavailableRatherThanWrongWhenNothingWasInvested() {
        assertThat(Returns.modifiedDietz(0, 0, List.of(), LocalDate.parse("2024-01-01"), LocalDate.parse("2024-12-31")))
                .isNaN();
        assertThat(Returns.modifiedDietz(100, 100, List.of(), LocalDate.parse("2024-01-01"), LocalDate.parse("2024-01-01")))
                .isNaN();
    }
}
