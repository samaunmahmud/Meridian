package com.meridian.backend.service.performance;

import com.meridian.backend.service.performance.Returns.Flow;
import com.meridian.backend.service.performance.Returns.MoneyWeighted;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * The same worked example {@code realReturn.test.js} reads, so the Java and JavaScript ports cannot
 * drift apart.
 *
 * <p>{@code real-return-example.json} holds its own answer key, and neither implementation wrote
 * it: every expected figure came from scipy's {@code brentq} run over a present-value function
 * written from the definition, and the five-year case from its closed form as well. A change here
 * that quietly alters the maths fails rather than re-baselining itself.
 */
class ReturnsFixtureTest {

    private static final double EXACT = 1e-12;

    private static JsonNode example() {
        try (InputStream file = ReturnsFixtureTest.class.getResourceAsStream("/real-return-example.json")) {
            return JsonMapper.builder().build().readTree(file);
        } catch (Exception cannotRead) {
            throw new IllegalStateException("real-return-example.json is missing", cannotRead);
        }
    }

    private static List<Flow> flows(JsonNode node) {
        List<Flow> flows = new ArrayList<>();
        for (JsonNode flow : node) {
            flows.add(new Flow(LocalDate.parse(flow.get("on").asString()), flow.get("amount").asDouble()));
        }
        return flows;
    }

    @TestFactory
    Stream<DynamicTest> everyMoneyWeightedCaseInTheFixture() {
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode one : example().get("moneyWeighted")) {
            tests.add(DynamicTest.dynamicTest(one.get("name").asString(), () -> {
                MoneyWeighted result = Returns.moneyWeighted(flows(one.get("flows")), one.get("endValue").asDouble(),
                        LocalDate.parse(one.get("endOn").asString()));

                assertThat(result.rate()).isCloseTo(one.get("rate").asDouble(), within(EXACT));
                assertThat(result.unique()).isEqualTo(one.get("unique").asBoolean());
                assertThat(result.available()).isTrue();
                assertThat(result.paidIn()).isCloseTo(one.get("paidIn").asDouble(), within(1e-9));
                assertThat(result.takenOut()).isCloseTo(one.get("takenOut").asDouble(), within(1e-9));
                assertThat(result.profit()).isCloseTo(one.get("profit").asDouble(), within(1e-9));
            }));
        }
        return tests.stream();
    }

    @TestFactory
    Stream<DynamicTest> everyCaseThatHasNoRate() {
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode one : example().get("noRate")) {
            tests.add(DynamicTest.dynamicTest(one.get("name").asString(), () -> {
                MoneyWeighted result = Returns.moneyWeighted(flows(one.get("flows")), one.get("endValue").asDouble(),
                        LocalDate.parse(one.get("endOn").asString()));

                assertThat(result.available()).isFalse();
                assertThat(result.rate()).isNaN();
                // What was made is arithmetic and never fails, even when no rate exists.
                assertThat(result.profit()).isCloseTo(one.get("profit").asDouble(), within(1e-9));
            }));
        }
        return tests.stream();
    }

    @Test
    void theBenchmarkCounterfactualMatchesTheFixture() {
        JsonNode one = example().get("matched");
        NavigableMap<LocalDate, Double> prices = new TreeMap<>();
        JsonNode days = one.get("priceDays");
        JsonNode values = one.get("prices");
        for (int i = 0; i < days.size(); i++) {
            prices.put(LocalDate.parse(days.get(i).asString()), values.get(i).asDouble());
        }
        Returns.Prices lookup = day -> {
            var entry = prices.floorEntry(day);
            return entry == null ? Double.NaN : entry.getValue();
        };

        Returns.Matched result = Returns.matched(flows(one.get("flows")), lookup,
                LocalDate.parse(one.get("endOn").asString()));

        assertThat(result.units()).isCloseTo(one.get("units").asDouble(), within(EXACT));
        assertThat(result.endValue()).isCloseTo(one.get("endValue").asDouble(), within(1e-8));
        assertThat(result.rate().rate()).isCloseTo(one.get("rate").asDouble(), within(EXACT));
        assertThat(result.missed()).isEqualTo(one.get("missed").asInt());
    }

    @Test
    void modifiedDietzMatchesTheFixture() {
        JsonNode one = example().get("modifiedDietz");

        double result = Returns.modifiedDietz(one.get("startValue").asDouble(), one.get("endValue").asDouble(),
                flows(one.get("flows")), LocalDate.parse(one.get("startOn").asString()),
                LocalDate.parse(one.get("endOn").asString()));

        assertThat(result).isCloseTo(one.get("result").asDouble(), within(EXACT));
    }
}
