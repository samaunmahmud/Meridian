package com.meridian.backend.service.stops;

import com.meridian.backend.service.stops.StopDistance.Bar;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * The same worked example {@code stops.test.js} reads, so the Java and JavaScript ports cannot
 * drift apart.
 *
 * <p>Neither implementation wrote the answer key. The closed-form figures came from SciPy
 * evaluating the same expression, and the formula behind them from a Monte Carlo of the random
 * walk itself, written in C and run with finer and finer sub-steps.
 */
class StopDistanceFixtureTest {

    /** The erf approximation is good to about 1.5e-7, so nothing is held tighter. */
    private static final double APPROXIMATION = 2e-7;

    private static JsonNode example() {
        try (InputStream file = StopDistanceFixtureTest.class.getResourceAsStream("/stop-distance-example.json")) {
            return JsonMapper.builder().build().readTree(file);
        } catch (Exception cannotRead) {
            throw new IllegalStateException("stop-distance-example.json is missing", cannotRead);
        }
    }

    private static List<Bar> bars(JsonNode node) {
        List<Bar> bars = new ArrayList<>();
        for (JsonNode bar : node) {
            bars.add(new Bar(bar.get("high").asDouble(), bar.get("low").asDouble(), bar.get("close").asDouble()));
        }
        return bars;
    }

    @TestFactory
    Stream<DynamicTest> everyClosedFormCaseInTheFixture() {
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode one : example().get("touchChance")) {
            tests.add(DynamicTest.dynamicTest(one.get("name").asString(), () ->
                    assertThat(StopDistance.touchChance(one.get("drop").asDouble(),
                            one.get("dailySigma").asDouble(), one.get("days").asInt()))
                            .isCloseTo(one.get("chance").asDouble(), within(APPROXIMATION))));
        }
        return tests.stream();
    }

    @Test
    void theSimulationApproachesTheClosedFormFromBelowAsItTakesFinerSteps() {
        // Not a test of the code so much as a record of why the figure is believed. Barrier
        // discretisation misses paths that dipped below and came back inside a step, so a coarse
        // simulation always undercounts, and refining it has to close the gap in one direction.
        JsonNode one = example().get("touchChance").get(0);
        JsonNode steps = one.get("monteCarlo");

        List<Double> values = new ArrayList<>();
        steps.propertyNames().forEach(name -> values.add(steps.get(name).asDouble()));

        for (int i = 1; i < values.size(); i++) {
            assertThat(values.get(i)).isGreaterThan(values.get(i - 1));
        }
        double finest = values.get(values.size() - 1);
        assertThat(finest).isLessThan(one.get("chance").asDouble());
        assertThat(one.get("chance").asDouble() - finest).isLessThan(0.01);
    }

    @TestFactory
    Stream<DynamicTest> theNormalCurveMatchesTheFixture() {
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode one : example().get("normalCdf")) {
            double z = one.get("z").asDouble();
            tests.add(DynamicTest.dynamicTest("Phi(" + z + ")", () ->
                    assertThat(StopDistance.normalCdf(z)).isCloseTo(one.get("value").asDouble(), within(APPROXIMATION))));
        }
        return tests.stream();
    }

    @Test
    void theStandardDeviationMatchesTheFixture() {
        JsonNode one = example().get("standardDeviation");
        double[] values = new double[one.get("values").size()];
        for (int i = 0; i < values.length; i++) {
            values[i] = one.get("values").get(i).asDouble();
        }

        assertThat(StopDistance.standardDeviation(values))
                .isCloseTo(one.get("result").asDouble(), within(1e-11));
    }

    @Test
    void theAverageTrueRangeMatchesTheFixture() {
        JsonNode one = example().get("averageTrueRange");

        assertThat(StopDistance.averageTrueRange(bars(one.get("bars")), one.get("days").asInt()))
                .isCloseTo(one.get("result").asDouble(), within(1e-11));
    }

    @Test
    void theGapDownCaseMatchesTheFixture() {
        JsonNode one = example().get("gapDown");

        assertThat(StopDistance.averageTrueRange(bars(one.get("bars")), one.get("days").asInt()))
                .isCloseTo(one.get("result").asDouble(), within(1e-11));
    }

    @Test
    void theIntradayDipMatchesTheFixture() {
        JsonNode one = example().get("intradayDip");

        assertThat(StopDistance.historicalTouches(bars(one.get("bars")), one.get("drop").asDouble(),
                one.get("days").asInt()))
                .containsExactly(one.get("touched").asInt(), one.get("windows").asInt());
    }
}
