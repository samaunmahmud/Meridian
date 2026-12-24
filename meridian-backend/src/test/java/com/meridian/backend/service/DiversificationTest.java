package com.meridian.backend.service;

import com.meridian.backend.service.Diversification.Holding;
import com.meridian.backend.service.Diversification.Spread;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.offset;

/**
 * The spread arithmetic, checked against an independent implementation rather than against itself.
 *
 * <p>The three price runs in {@code diversification-example.json} were generated with numpy and put
 * through numpy's own {@code cov} and {@code corrcoef}: A and B share a driver, C does not. Every
 * expected figure in that file is numpy's answer, so a change here that quietly alters the maths
 * fails rather than re-baselining itself.
 */
class DiversificationTest {

    private static JsonNode example() {
        try (InputStream file = DiversificationTest.class.getResourceAsStream("/diversification-example.json")) {
            return JsonMapper.builder().build().readTree(file);
        } catch (Exception cannotRead) {
            throw new IllegalStateException("the worked example is missing", cannotRead);
        }
    }

    private static List<Double> closes(JsonNode example, String symbol) {
        List<Double> out = new ArrayList<>();
        example.path("closes").path(symbol).forEach(price -> out.add(price.asDouble()));
        return out;
    }

    private static List<Holding> fromExample(JsonNode example) {
        List<Holding> holdings = new ArrayList<>();
        for (String symbol : List.of("A", "B", "C")) {
            holdings.add(new Holding(symbol, example.path("weights").path(symbol).asDouble(), closes(example, symbol)));
        }
        return holdings;
    }

    /** A run of closes whose day-on-day returns are exactly `returns`. */
    private static List<Double> from(double... returns) {
        List<Double> closes = new ArrayList<>();
        double price = 100;
        closes.add(price);
        for (double daily : returns) {
            price *= 1 + daily;
            closes.add(price);
        }
        return closes;
    }

    /** `days` returns drawn with a fixed seed, so the test is the same every run. */
    private static List<Double> wandering(int days, double sigma, long seed) {
        Random rng = new Random(seed);
        double[] returns = new double[days];
        for (int i = 0; i < days; i++) {
            returns[i] = rng.nextGaussian() * sigma;
        }
        return from(returns);
    }

    @Test
    void everyFigureMatchesNumpy() {
        JsonNode example = example();
        JsonNode expected = example.path("expected");

        Spread spread = Diversification.of(fromExample(example));

        assertThat(spread).isNotNull();
        assertThat(spread.ratio()).isEqualByComparingTo(expected.path("ratio").decimalValue());
        assertThat(spread.independentBets()).isEqualByComparingTo(expected.path("independentBets").decimalValue());
        assertThat(spread.portfolioVol()).isEqualByComparingTo(expected.path("portfolioVolPct").decimalValue());
        assertThat(spread.averageVol()).isEqualByComparingTo(expected.path("averageVolPct").decimalValue());
        assertThat(spread.averageCorrelation()).isEqualByComparingTo(expected.path("averageCorrelation").decimalValue());
        assertThat(spread.closestPair().a()).isEqualTo(expected.path("closestPair").path("a").asString());
        assertThat(spread.closestPair().b()).isEqualTo(expected.path("closestPair").path("b").asString());
        assertThat(spread.closestPair().correlation())
                .isEqualByComparingTo(expected.path("closestPair").path("correlation").decimalValue());
    }

    @Test
    void theSummaryNamesTheTwoThatMoveTogetherAndWhatItAddsUpTo() {
        Spread spread = Diversification.of(fromExample(example()));

        assertThat(spread.summary())
                .contains("behave like about 1.8 independent ones")
                .contains("A and B move together most (correlation 0.82)")
                .contains("the average pair is 0.42");
    }

    @Test
    void twoHoldingsThatMoveIdenticallyAreOneBetHoweverTheyAreSplit() {
        List<Double> same = wandering(60, 0.01, 7);

        Spread spread = Diversification.of(List.of(
                new Holding("ONE", 0.5, same), new Holding("TWO", 0.5, same)));

        assertThat(spread.ratio()).isEqualByComparingTo("1.00");
        assertThat(spread.independentBets()).isEqualByComparingTo("1.0");
        assertThat(spread.averageCorrelation()).isEqualByComparingTo("1.00");
        assertThat(spread.summary()).contains("behave like about 1.0 independent ones");
    }

    /**
     * Two positions that cancel divide by a volatility of nearly nothing, which sends the raw ratio
     * into the millions. That is arithmetically true and useless to read, and it is not a spread at
     * all: it is a hedge. The figure is capped and the words say what is really happening.
     */
    @Test
    void twoThatMoveOppositelyAreCalledAHedgeRatherThanPerfectDiversification() {
        double[] up = new Random(11).doubles(60, -0.02, 0.02).toArray();
        double[] down = new double[up.length];
        for (int i = 0; i < up.length; i++) {
            down[i] = -up[i];
        }

        Spread spread = Diversification.of(List.of(
                new Holding("UP", 0.5, from(up)), new Holding("DOWN", 0.5, from(down))));

        assertThat(spread.averageCorrelation().doubleValue()).isLessThan(-0.9);
        assertThat(spread.portfolioVol().doubleValue()).isLessThan(spread.averageVol().doubleValue());
        assertThat(spread.independentBets()).as("never more independent things than things held")
                .isEqualByComparingTo("2.0");
        assertThat(spread.ratio()).isEqualByComparingTo("1.41");
        assertThat(spread.summary()).contains("move against each other").contains("hedge rather than a spread");
    }

    @Test
    void aHoldingWithTooLittleHistoryIsNamedRatherThanQuietlyDropped() {
        Spread spread = Diversification.of(List.of(
                new Holding("LONG", 0.4, wandering(60, 0.01, 1)),
                new Holding("ALSO", 0.4, wandering(60, 0.015, 2)),
                new Holding("NEW", 0.2, wandering(5, 0.01, 3))));

        assertThat(spread.holdingsCounted()).isEqualTo(2);
        assertThat(spread.skipped()).containsExactly("NEW");
        assertThat(spread.summary()).contains("Left out for want of price history: NEW");
    }

    @Test
    void theWeightsAreRescaledOverWhatIsLeftSoTheyStillAddToOne() {
        List<Double> a = wandering(60, 0.01, 21);
        List<Double> b = wandering(60, 0.02, 22);

        // The same two holdings, once on their own and once beside a third with no history.
        Spread alone = Diversification.of(List.of(new Holding("A", 0.5, a), new Holding("B", 0.5, b)));
        Spread beside = Diversification.of(List.of(
                new Holding("A", 0.25, a), new Holding("B", 0.25, b), new Holding("NEW", 0.5, List.of(100.0))));

        assertThat(beside.ratio()).isEqualByComparingTo(alone.ratio());
        assertThat(beside.portfolioVol()).isEqualByComparingTo(alone.portfolioVol());
    }

    @Test
    void theRunsAreCutToTheShortestSoTheyLineUpDayForDay() {
        List<Double> longer = wandering(90, 0.01, 31);
        List<Double> shorter = wandering(40, 0.01, 32);

        Spread spread = Diversification.of(List.of(
                new Holding("LONG", 0.5, longer), new Holding("SHORT", 0.5, shorter)));

        // 40 returns from the shorter run, so both are measured over the same 40 days.
        Spread sameDays = Diversification.of(List.of(
                new Holding("LONG", 0.5, longer.subList(longer.size() - 41, longer.size())),
                new Holding("SHORT", 0.5, shorter)));
        assertThat(spread.ratio()).isEqualByComparingTo(sameDays.ratio());
        assertThat(spread.averageCorrelation()).isEqualByComparingTo(sameDays.averageCorrelation());
    }

    @Test
    void oneHoldingOrNoneSaysNothingRatherThanClaimingPerfectSpread() {
        assertThat(Diversification.of(List.of())).isNull();
        assertThat(Diversification.of(List.of(new Holding("ONLY", 1.0, wandering(60, 0.01, 41))))).isNull();
        assertThat(Diversification.of(List.of(
                new Holding("ONE", 0.5, wandering(60, 0.01, 42)),
                new Holding("NEW", 0.5, List.of(100.0, 101.0)))))
                .as("one usable holding is still one").isNull();
    }

    @Test
    void aHoldingWorthNothingIsLeftOut() {
        Spread spread = Diversification.of(List.of(
                new Holding("REAL", 0.6, wandering(60, 0.01, 51)),
                new Holding("ALSO", 0.4, wandering(60, 0.01, 52)),
                new Holding("SOLD", 0.0, wandering(60, 0.01, 53))));

        assertThat(spread.skipped()).containsExactly("SOLD");
        assertThat(spread.holdingsCounted()).isEqualTo(2);
    }

    @Test
    void pricesThatNeverMoveAreNoBenefitRatherThanInfiniteBenefit() {
        List<Double> flat = new ArrayList<>();
        for (int i = 0; i <= 60; i++) {
            flat.add(50.0);
        }

        Spread spread = Diversification.of(List.of(
                new Holding("FLAT", 0.5, flat), new Holding("ALSO_FLAT", 0.5, flat)));

        assertThat(spread.ratio()).isEqualByComparingTo("1.00");
        assertThat(spread.portfolioVol()).isEqualByComparingTo(BigDecimal.ZERO.setScale(2));
        assertThat(spread.averageCorrelation()).isEqualByComparingTo(BigDecimal.ZERO.setScale(2));
    }

    @Test
    void theArithmeticItselfMatchesTheTextbookDefinitions() {
        double[] values = {0.01, -0.02, 0.015, 0.0, 0.03};

        // Sample standard deviation, dividing by n-1.
        assertThat(Diversification.standardDeviation(values)).isCloseTo(0.0185742, offset(1e-6));
        assertThat(Diversification.covariance(values, values))
                .isCloseTo(Math.pow(Diversification.standardDeviation(values), 2), offset(1e-12));
        double[] returns = Diversification.dailyReturns(List.of(100.0, 110.0, 99.0));
        assertThat(returns).hasSize(2);
        assertThat(returns[0]).isCloseTo(0.1, offset(1e-12));
        assertThat(returns[1]).isCloseTo(-0.1, offset(1e-12));
        assertThat(Diversification.dailyReturns(List.of(100.0))).isEmpty();
        assertThat(Diversification.dailyReturns(null)).isEmpty();
        assertThat(Diversification.correlationOf(0.5, 0, 2)).as("something that never moves").isZero();
    }
}
