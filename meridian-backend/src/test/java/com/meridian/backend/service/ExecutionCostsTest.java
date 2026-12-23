package com.meridian.backend.service;

import com.meridian.backend.model.OrderType;
import com.meridian.backend.service.ExecutionCosts.Cost;
import com.meridian.backend.service.ExecutionCosts.Day;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.offset;

/**
 * The two estimators are checked against an independent implementation, not against themselves: the
 * ten-day series in {@link #TEN_DAYS}, overnight gaps and all, was run through the Corwin-Schultz and
 * Bekker-Parkinson functions of the Python package `financetoolkit` (8.x), which generates its models
 * from the papers. It gives a spread of 0.004305 and a daily volatility of 0.008999 for this series;
 * the expectations below are those numbers.
 */
class ExecutionCostsTest {

    private static Day day(int offset, String high, String low, String close) {
        return new Day(LocalDate.of(2026, 11, 2).plusDays(offset), new BigDecimal(high), new BigDecimal(low),
                new BigDecimal(close));
    }

    /** Ten days with two overnight gaps: day four opens well above day three's close, day seven well below. */
    private static final List<Day> TEN_DAYS = List.of(
            day(0, "101.20", "99.80", "100.40"), day(1, "101.90", "100.10", "101.50"),
            day(2, "102.40", "100.90", "101.10"), day(3, "106.80", "105.20", "106.20"),
            day(4, "107.10", "105.60", "105.90"), day(5, "106.40", "104.80", "105.10"),
            day(6, "99.40", "97.90", "98.30"), day(7, "99.10", "97.20", "97.60"),
            day(8, "98.80", "96.90", "98.40"), day(9, "99.60", "98.00", "99.20"));

    /**
     * The same file is read by the browser demo's own copy of this model
     * ({@code meridian-frontend/src/demo/executionCost.test.js}), so the two cannot drift apart about
     * what an order costs.
     */
    @TestFactory
    List<DynamicTest> theSharedExamplesComeOutTheSameHere() throws Exception {
        JsonNode examples;
        try (InputStream file = getClass().getResourceAsStream("/execution-cost-examples.json")) {
            examples = JsonMapper.builder().build().readTree(file);
        }
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode example : examples) {
            tests.add(DynamicTest.dynamicTest(example.get("name").asString(), () -> {
                List<Day> days = new ArrayList<>();
                int offset = 0;
                for (JsonNode bar : example.get("days")) {
                    days.add(day(offset++, bar.get(0).asString(), bar.get(1).asString(), bar.get(2).asString()));
                }
                BigDecimal spread = ExecutionCosts.spreadFrom(days);
                Double volatility = ExecutionCosts.volatilityFrom(days);
                if (example.get("spread").isNull()) {
                    assertThat(spread).isNull();
                } else {
                    assertThat(spread.doubleValue()).isCloseTo(example.get("spread").asDouble(), offset(1e-8));
                }
                if (example.get("volatility").isNull()) {
                    assertThat(volatility).isNull();
                } else {
                    assertThat(volatility).isCloseTo(example.get("volatility").asDouble(), offset(1e-8));
                }

                Cost cost = ExecutionCosts.of(OrderType.valueOf(example.get("side").asString()),
                        new BigDecimal(example.get("referencePrice").asString()),
                        new BigDecimal(example.get("quantity").asString()), spread, volatility,
                        example.get("volume").isNull() ? null : example.get("volume").asLong());

                assertThat(cost.spreadCost()).isEqualByComparingTo(example.get("spreadCost").asString());
                assertThat(cost.impactCost()).isEqualByComparingTo(example.get("impactCost").asString());
                assertThat(cost.totalCost()).isEqualByComparingTo(example.get("totalCost").asString());
                assertThat(cost.fillPrice()).isEqualByComparingTo(example.get("fillPrice").asString());
                assertThat(cost.totalBps()).isEqualByComparingTo(example.get("totalBps").asString());
                assertThat(cost.capped()).isEqualTo(example.get("capped").asBoolean());
            }));
        }
        return tests;
    }

    @Test
    void theSpreadMatchesAnIndependentImplementationOfCorwinAndSchultz() {
        BigDecimal spread = ExecutionCosts.spreadFrom(TEN_DAYS);

        assertThat(spread).isNotNull();
        assertThat(spread.doubleValue()).isCloseTo(0.004305, offset(0.000001));
    }

    @Test
    void theVolatilityMatchesAnIndependentImplementationOfBekkerAndParkinson() {
        Double volatility = ExecutionCosts.volatilityFrom(TEN_DAYS);

        assertThat(volatility).isNotNull();
        assertThat(volatility).isCloseTo(0.008999, offset(0.000001));
    }

    @Test
    void anOvernightGapIsTakenOutBeforeTheRangesAreCompared() {
        // Section III.B of the paper: a day that opens clear of the previous close is shifted back by
        // the gap, so what is left is the day's own range. These two series are the same series: the
        // second day of the first opens 9 dollars above the previous close, and shifting it down by
        // that gap gives exactly the second day of the other.
        List<Day> gapped = List.of(day(0, "102", "98", "100"), day(1, "113", "109", "111"));
        List<Day> alreadyTouching = List.of(day(0, "102", "98", "100"), day(1, "104", "100", "101"));

        assertThat(ExecutionCosts.volatilityFrom(gapped))
                .isNotNull()
                .isEqualTo(ExecutionCosts.volatilityFrom(alreadyTouching))
                .isCloseTo(0.0299678, offset(0.0000001));
    }

    @Test
    void aPairWhoseRangeIsAllMovementAndNoSpreadCountsAsZero() {
        // A day inside the next day's range: the two-day range is wide against the single days, which
        // the paper reads as a negative spread and sets to zero.
        List<Day> moving = List.of(day(0, "100.10", "100.00", "100.05"), day(1, "120.00", "80.00", "100.00"));

        assertThat(ExecutionCosts.spreadFrom(moving)).isLessThan(new BigDecimal("0.00001"));
    }

    @Test
    void daysWithoutARangeAreLeftOutAndTooFewLeavesNoEstimate() {
        assertThat(ExecutionCosts.spreadFrom(null)).isNull();
        assertThat(ExecutionCosts.spreadFrom(List.of())).isNull();
        assertThat(ExecutionCosts.spreadFrom(List.of(day(0, "101", "99", "100")))).isNull();
        assertThat(ExecutionCosts.spreadFrom(List.of(
                new Day(LocalDate.of(2026, 11, 2), new BigDecimal("101"), null, new BigDecimal("100")),
                new Day(LocalDate.of(2026, 11, 3), new BigDecimal("99"), new BigDecimal("101"), null))))
                .as("a missing low, a high below its low and a missing close are all unusable").isNull();
        assertThat(ExecutionCosts.volatilityFrom(List.of(day(0, "101", "99", "100")))).isNull();
    }

    @Test
    void theSquareRootLawGrowsWithTheRootOfTheSizeNotTheSize() {
        BigDecimal small = ExecutionCosts.impactFraction(0.02, new BigDecimal("10000"), 1_000_000L);
        BigDecimal fourTimes = ExecutionCosts.impactFraction(0.02, new BigDecimal("40000"), 1_000_000L);

        // Four times the order is twice the impact: 0.7 * 0.02 * sqrt(0.01) = 0.0014.
        assertThat(small.doubleValue()).isCloseTo(0.0014, offset(0.0000001));
        assertThat(fourTimes.doubleValue()).isCloseTo(2 * small.doubleValue(), offset(0.0000001));
    }

    @Test
    void withoutAVolumeTheSizeOfTheOrderIsLeftOutRatherThanGuessed() {
        assertThat(ExecutionCosts.impactFraction(0.02, new BigDecimal("1000"), null)).isNull();
        assertThat(ExecutionCosts.impactFraction(null, new BigDecimal("1000"), 1_000_000L)).isNull();
        assertThat(ExecutionCosts.impactFraction(0.02, new BigDecimal("1000"), 0L)).isNull();

        Cost cost = ExecutionCosts.of(OrderType.BUY, new BigDecimal("190.0000"), new BigDecimal("100"),
                new BigDecimal("0.0020"), 0.02, null);

        assertThat(cost.impactCost()).isEqualByComparingTo("0");
        assertThat(cost.basis()).contains("no volume for it, so the impact of the order's size is not included");
    }

    @Test
    void aBuyPaysTheCostAndASellGivesItUp() {
        BigDecimal spread = new BigDecimal("0.0040");   // 40 bps, so 20 bps a side
        BigDecimal reference = new BigDecimal("200.0000");

        Cost buy = ExecutionCosts.of(OrderType.BUY, reference, new BigDecimal("100"), spread, 0.01, 10_000_000L);
        Cost sell = ExecutionCosts.of(OrderType.SELL, reference, new BigDecimal("100"), spread, 0.01, 10_000_000L);

        assertThat(buy.spreadCost()).isEqualByComparingTo("0.4000");
        assertThat(buy.fillPrice()).isGreaterThan(reference);
        assertThat(sell.fillPrice()).isLessThan(reference);
        assertThat(buy.fillPrice().subtract(reference)).isEqualByComparingTo(reference.subtract(sell.fillPrice()));
        assertThat(buy.totalCost()).isEqualByComparingTo(buy.spreadCost().add(buy.impactCost()));
        assertThat(buy.totalFor(new BigDecimal("100"))).isEqualByComparingTo(buy.totalCost().multiply(new BigDecimal("100")));
        // 0.4000 of 200 is 20 basis points, plus a little impact.
        assertThat(buy.totalBps().doubleValue()).isBetween(20.0, 21.0);
    }

    @Test
    void anEstimateWilderThanTheCapIsReinedInAndSaysSo() {
        Cost cost = ExecutionCosts.of(OrderType.BUY, new BigDecimal("50.0000"), new BigDecimal("900000"),
                new BigDecimal("0.0400"), 0.09, 1_000_000L);

        assertThat(cost.capped()).isTrue();
        // 5% of 50, to within the hundredth of a cent each half is rounded up by.
        assertThat(cost.totalCost()).isEqualByComparingTo("2.5001");
        assertThat(cost.spreadCost().add(cost.impactCost())).isEqualByComparingTo(cost.totalCost());
        assertThat(cost.basis()).contains("capped at 5% of the price");
    }

    @Test
    void withNoHistoryAtAllTheOrderFillsAtTheLastTradedPriceAndTheReasonIsSaid() {
        Cost cost = ExecutionCosts.of(OrderType.BUY, new BigDecimal("190.0000"), new BigDecimal("100"),
                null, null, null);

        assertThat(cost.fillPrice()).isEqualByComparingTo("190.0000");
        assertThat(cost.totalCost()).isEqualByComparingTo("0");
        assertThat(cost.totalBps()).isEqualByComparingTo("0");
        assertThat(cost.basis()).isEqualTo(
                "No spread or volume history for this ticker yet, so this fills at the last traded price.");
    }

    @Test
    void aSpreadTooSmallToBelieveIsFlooredAtOneBasisPoint() {
        Cost cost = ExecutionCosts.of(OrderType.BUY, new BigDecimal("100.0000"), new BigDecimal("1"),
                new BigDecimal("0.0000001"), null, null);

        assertThat(cost.spreadCost()).isEqualByComparingTo("0.0050"); // half of one basis point of 100
        assertThat(cost.basis()).contains("smaller than a basis point");
    }

    @Test
    void aSellCanNeverBeWorthLessThanNothing() {
        Cost cost = ExecutionCosts.of(OrderType.SELL, new BigDecimal("0.0100"), new BigDecimal("1000000"),
                new BigDecimal("0.0400"), 0.09, 1_000L);

        assertThat(cost.fillPrice()).isGreaterThan(BigDecimal.ZERO);
    }

    @Test
    void theCostIsRoundedAgainstTheTraderNeverTowardsThem() {
        // A spread that lands between two hundredths of a cent: a buy pays the higher of the two.
        Cost buy = ExecutionCosts.of(OrderType.BUY, new BigDecimal("33.3333"), new BigDecimal("1"),
                new BigDecimal("0.00033"), null, null);

        assertThat(buy.spreadCost()).isEqualByComparingTo("0.0055"); // 33.3333 * 0.000165 = 0.00549999...
    }

    @Test
    void aMonthOfQuietDaysCostsFarLessThanAMonthOfWildOnes() {
        List<Day> quiet = new ArrayList<>();
        List<Day> wild = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            quiet.add(day(i, "100.05", "99.95", "100.00"));
            wild.add(day(i, "104.00", "96.00", "100.00"));
        }

        BigDecimal quietSpread = ExecutionCosts.spreadFrom(quiet);
        BigDecimal wildSpread = ExecutionCosts.spreadFrom(wild);

        assertThat(quietSpread).isNotNull();
        assertThat(wildSpread).isNotNull();
        assertThat(wildSpread).isGreaterThan(quietSpread);
        // Days of identical range with no drift put all of that range down to the spread, so the
        // volatility left over is nothing. That is the estimator's own answer, not a special case.
        assertThat(ExecutionCosts.volatilityFrom(quiet)).isEqualTo(0.0);
        assertThat(ExecutionCosts.volatilityFrom(wild)).isEqualTo(0.0);
        assertThat(ExecutionCosts.volatilityFrom(TEN_DAYS)).isGreaterThan(0.0);
    }

    @Test
    void theDayRecordKnowsWhatItCanBeUsedFor() {
        assertThat(day(0, "101", "99", "100").usable()).isTrue();
        assertThat(new Day(LocalDate.of(2026, 11, 2), new BigDecimal("99"), new BigDecimal("101"),
                new BigDecimal("100")).usable()).as("a high below its low").isFalse();
        assertThat(new Day(LocalDate.of(2026, 11, 2), new BigDecimal("101"), BigDecimal.ZERO,
                new BigDecimal("100")).usable()).as("a low of zero has no logarithm").isFalse();
    }
}
