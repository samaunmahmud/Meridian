package com.meridian.backend.service.lab;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * The worked example that {@code tools/strategy_lab_reference.py} wrote and {@code strategyLab.test.js}
 * also reads. Neither port produced the answers it is held to.
 */
class StrategyLabFixtureTest {

    private static final double CLOSE = 1e-9;

    private static JsonNode example() {
        try (InputStream file = StrategyLabFixtureTest.class.getResourceAsStream("/strategy-lab-example.json")) {
            return JsonMapper.builder().build().readTree(file);
        } catch (Exception cannotRead) {
            throw new IllegalStateException("strategy-lab-example.json is missing", cannotRead);
        }
    }

    private static double[] numbers(JsonNode node) {
        double[] values = new double[node.size()];
        for (int i = 0; i < values.length; i++) {
            values[i] = node.get(i).asDouble();
        }
        return values;
    }

    @Test
    void theDiceRollTheSameNumbersInEveryLanguage() {
        JsonNode dice = example().get("dice");
        Dice one = new Dice(dice.get("seed").asInt());
        for (JsonNode expected : dice.get("uniform")) {
            assertThat(one.next()).isEqualTo(expected.asDouble());
        }

        double[] twelve = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11};
        new Dice(dice.get("seed").asInt()).shuffle(twelve);
        assertThat(twelve).containsExactly(numbers(dice.get("shuffleOfTwelve")));

        assertThat(Dice.patternlessMarket(dice.get("seed").asInt(), 6, 0.012))
                .containsExactly(numbers(dice.get("market")), within(CLOSE));
    }

    @TestFactory
    Stream<DynamicTest> everyCaseMatchesTheReference() {
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode one : example().get("cases")) {
            tests.add(DynamicTest.dynamicTest(one.get("name").asString(), () -> matches(one)));
        }
        return tests.stream();
    }

    private static void matches(JsonNode one) {
        Set<Rule.Family> families = EnumSet.noneOf(Rule.Family.class);
        one.get("families").forEach(name -> families.add(Rule.Family.valueOf(name.asString())));
        StrategyLab.Report report = StrategyLab.run(numbers(one.get("closes")), families,
                one.get("cost").asDouble(), one.get("daysPerYear").asInt());
        JsonNode expected = one.get("expected");

        assertThat(report.firstDay()).isEqualTo(expected.get("firstDay").asInt());
        assertThat(report.days()).isEqualTo(expected.get("days").asInt());
        assertThat(report.best()).isEqualTo(expected.get("best").asInt());
        assertThat(report.scores()).hasSize(expected.get("scores").size());
        for (int i = 0; i < report.scores().size(); i++) {
            JsonNode score = expected.get("scores").get(i);
            Rule rule = report.rules().get(i);
            assertThat(rule.family().name()).isEqualTo(score.get("rule").get(0).asString());
            assertThat(rule.first()).isEqualTo(score.get("rule").get(1).asInt());
            assertThat(rule.second()).isEqualTo(score.get("rule").get(2).asInt());
            assertThat(rule.level()).isEqualTo(score.get("rule").get(3).asDouble());
            StrategyLab.Score mine = report.scores().get(i);
            assertThat(mine.sharpe()).as("%s", rule).isCloseTo(score.get("sharpe").asDouble(), within(CLOSE));
            assertThat(mine.growth()).as("%s", rule).isCloseTo(score.get("growth").asDouble(), within(CLOSE));
            assertThat(mine.exposure()).as("%s", rule).isCloseTo(score.get("exposure").asDouble(), within(CLOSE));
            assertThat(mine.trades()).as("%s", rule).isEqualTo(score.get("trades").asInt());
        }
        assertThat(report.hold().sharpe()).isCloseTo(expected.get("hold").get("sharpe").asDouble(), within(CLOSE));
        assertThat(report.hold().growth()).isCloseTo(expected.get("hold").get("growth").asDouble(), within(CLOSE));

        JsonNode luck = expected.get("luck");
        assertThat(report.luck().pValue()).isCloseTo(luck.get("pValue").asDouble(), within(CLOSE));
        assertThat(report.luck().typicalBest()).isCloseTo(luck.get("typicalBest").asDouble(), within(CLOSE));
        assertThat(report.luck().unusualBest()).isCloseTo(luck.get("unusualBest").asDouble(), within(CLOSE));
        assertThat(report.luck().yours()).containsExactly(numbers(luck.get("yours")), within(CLOSE));
        assertThat(report.luck().shuffled()).containsExactly(numbers(luck.get("shuffled")), within(CLOSE));

        JsonNode overfit = expected.get("overfit");
        assertThat(report.overfit().splits()).isEqualTo(overfit.get("splits").asInt()).isEqualTo(12870);
        assertThat(report.overfit().probability()).isCloseTo(overfit.get("probability").asDouble(), within(CLOSE));
        assertThat(report.overfit().lossShare()).isCloseTo(overfit.get("lossShare").asDouble(), within(CLOSE));
        assertThat(report.overfit().medianLearning()).isCloseTo(overfit.get("medianLearning").asDouble(), within(CLOSE));
        assertThat(report.overfit().medianAfter()).isCloseTo(overfit.get("medianAfter").asDouble(), within(CLOSE));

        JsonNode holdOut = expected.get("holdOut");
        assertThat(report.holdOut().winner()).isEqualTo(holdOut.get("winner").asInt());
        assertThat(report.holdOut().splitAt()).isEqualTo(holdOut.get("splitAt").asInt());
        assertThat(report.holdOut().learning()).isCloseTo(holdOut.get("learning").asDouble(), within(CLOSE));
        assertThat(report.holdOut().after()).isCloseTo(holdOut.get("after").asDouble(), within(CLOSE));
        assertThat(report.holdOut().holdAfter()).isCloseTo(holdOut.get("holdAfter").asDouble(), within(CLOSE));
    }
}
