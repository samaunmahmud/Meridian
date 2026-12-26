package com.meridian.backend.service.concentration;

import com.meridian.backend.service.concentration.LookThrough.Constituent;
import com.meridian.backend.service.concentration.LookThrough.Fund;
import com.meridian.backend.service.concentration.LookThrough.Look;
import com.meridian.backend.service.concentration.LookThrough.Position;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * The same worked examples {@code lookThrough.test.js} reads, so the Java and JavaScript ports
 * cannot drift apart.
 *
 * <p>Neither port wrote the answer key. It came from a third implementation in Python, written
 * from the definitions, and the claim that the interval really does contain the truth was checked
 * separately by searching five million random realisations of the unseen money for one that
 * escaped it.
 */
class LookThroughFixtureTest {

    /** Fractions live between 0 and 1, where a double has room to spare. */
    private static final double EXACT = 1e-12;

    /**
     * Money does not. The invested total runs to thousands, where one unit in the last place of a
     * double is already about 1e-12, and the answer key is Python, whose built-in sum compensates
     * for rounding as it goes while this class adds up in a plain loop. The key is kept at the
     * more accurate value rather than degraded to match the ports.
     */
    private static final double MONEY = 1e-9;

    private static JsonNode example() {
        try (InputStream file = LookThroughFixtureTest.class.getResourceAsStream("/look-through-example.json")) {
            return JsonMapper.builder().build().readTree(file);
        } catch (Exception cannotRead) {
            throw new IllegalStateException("look-through-example.json is missing", cannotRead);
        }
    }

    private static List<Constituent> constituents(JsonNode node) {
        List<Constituent> inside = new ArrayList<>();
        for (JsonNode one : node) {
            inside.add(new Constituent(one.get("symbol").asString(), one.get("weight").asDouble()));
        }
        return inside;
    }

    private static Look run(JsonNode one) {
        List<Position> positions = new ArrayList<>();
        for (JsonNode p : one.get("positions")) {
            positions.add(new Position(p.get("symbol").asString(), p.get("value").asDouble()));
        }
        Map<String, Fund> funds = new LinkedHashMap<>();
        one.get("funds").properties().forEach(entry ->
                funds.put(entry.getKey(), new Fund(entry.getKey(), constituents(entry.getValue()))));
        return LookThrough.of(positions, funds);
    }

    @TestFactory
    Stream<DynamicTest> everyCaseInTheFixture() {
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode one : example().get("cases")) {
            tests.add(DynamicTest.dynamicTest(one.get("name").asString(), () -> {
                Look look = run(one);
                assertThat(look.invested()).isCloseTo(one.get("invested").asDouble(), within(MONEY));
                assertThat(look.seenThrough()).isCloseTo(one.get("seenThrough").asDouble(), within(EXACT));
                assertThat(look.unattributed()).isCloseTo(one.get("unattributed").asDouble(), within(EXACT));
                assertThat(look.holdings().atLeast()).isCloseTo(one.get("atLeast").asDouble(), within(EXACT));
                assertThat(look.holdings().atMost()).isCloseTo(one.get("atMost").asDouble(), within(EXACT));

                JsonNode wanted = one.get("exposures");
                assertThat(look.exposures()).hasSize(wanted.size());
                for (int i = 0; i < wanted.size(); i++) {
                    LookThrough.Exposure got = look.exposures().get(i);
                    assertThat(got.symbol()).isEqualTo(wanted.get(i).get("symbol").asString());
                    assertThat(got.through().name()).isEqualTo(wanted.get(i).get("through").asString());
                    assertThat(got.share()).isCloseTo(wanted.get(i).get("share").asDouble(), within(EXACT));
                    assertThat(got.direct()).isCloseTo(wanted.get(i).get("direct").asDouble(), within(MONEY));
                    assertThat(got.inside()).isCloseTo(wanted.get(i).get("inside").asDouble(), within(MONEY));
                }
            }));
        }
        return tests.stream();
    }

    @TestFactory
    Stream<DynamicTest> everyOverlapInTheFixture() {
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode one : example().get("shared")) {
            tests.add(DynamicTest.dynamicTest(one.get("name").asString(), () ->
                    assertThat(LookThrough.shared(new Fund("one", constituents(one.get("one"))),
                            new Fund("other", constituents(one.get("other")))))
                            .isCloseTo(one.get("result").asDouble(), within(EXACT))));
        }
        return tests.stream();
    }
}
