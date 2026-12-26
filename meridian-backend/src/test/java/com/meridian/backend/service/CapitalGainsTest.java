package com.meridian.backend.service;

import com.meridian.backend.exception.InvalidRequestException;
import com.meridian.backend.service.CapitalGains.Disposal;
import com.meridian.backend.service.CapitalGains.Match;
import com.meridian.backend.service.CapitalGains.Result;
import com.meridian.backend.service.CapitalGains.Rule;
import com.meridian.backend.service.CapitalGains.Trade;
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
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CapitalGainsTest {

    private static Trade buy(String date, String quantity, String value, String fee) {
        return new Trade(true, LocalDate.parse(date), new BigDecimal(quantity), new BigDecimal(value), new BigDecimal(fee));
    }

    private static Trade sell(String date, String quantity, String value, String fee) {
        return new Trade(false, LocalDate.parse(date), new BigDecimal(quantity), new BigDecimal(value), new BigDecimal(fee));
    }

    // The browser demo's version of these rules is tested against the same file (src/demo/tax.test.js).
    @TestFactory
    List<DynamicTest> agreesWithHmrcsOwnExamples() throws Exception {
        JsonNode examples;
        try (InputStream file = getClass().getResourceAsStream("/hmrc-examples.json")) {
            examples = JsonMapper.builder().build().readTree(file);
        }
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode example : examples) {
            tests.add(DynamicTest.dynamicTest(example.get("name").asString(), () -> check(example)));
        }
        assertThat(tests).hasSize(6);
        return tests;
    }

    private static void check(JsonNode example) {
        List<Trade> trades = new ArrayList<>();
        for (JsonNode t : example.get("trades")) {
            trades.add(new Trade(t.get(0).asString().equals("BUY"), LocalDate.parse(t.get(1).asString()),
                    t.get(2).decimalValue(), t.get(3).decimalValue(), BigDecimal.ZERO));
        }
        Result result = CapitalGains.of(trades);

        assertThat(result.disposals()).hasSize(example.get("disposals").size());
        for (int i = 0; i < result.disposals().size(); i++) {
            Disposal actual = result.disposals().get(i);
            JsonNode expected = example.get("disposals").get(i);
            assertThat(actual.date()).isEqualTo(expected.get("date").asString());
            assertThat(actual.gain()).isEqualByComparingTo(expected.get("gain").decimalValue());
            assertThat(actual.matches()).hasSize(expected.get("matches").size());
            for (int m = 0; m < actual.matches().size(); m++) {
                Match match = actual.matches().get(m);
                JsonNode wanted = expected.get("matches").get(m);
                assertThat(match.rule()).isEqualTo(Rule.valueOf(wanted.get(0).asString()));
                assertThat(match.quantity()).isEqualByComparingTo(wanted.get(1).decimalValue());
                assertThat(CapitalGains.pence(match.cost())).isEqualByComparingTo(wanted.get(2).decimalValue());
            }
        }
        assertThat(result.poolQuantity()).isEqualByComparingTo(example.get("pool").get(0).decimalValue());
        assertThat(CapitalGains.pence(result.poolCost())).isEqualByComparingTo(example.get("pool").get(1).decimalValue());
    }

    @Test
    void commissionAddsToTheCostAndComesOffTheSale() {
        Disposal sale = CapitalGains.of(List.of(buy("2026-05-01", "10", "100", "2"), sell("2026-07-01", "5", "80", "3"))).disposals().getFirst();
        assertThat(sale.costs()).isEqualByComparingTo("54"); // half of 102, and 3 to sell
        assertThat(sale.gain()).isEqualByComparingTo("26");
    }

    @Test
    void severalSalesOnOneDayAreOneSaleWhateverTheOrder() {
        Result result = CapitalGains.of(List.of(sell("2026-07-01", "2", "30", "1"), buy("2026-07-01", "3", "30", "0"),
                buy("2026-05-01", "10", "50", "0"), sell("2026-07-01", "4", "60", "1")));
        Disposal sale = result.disposals().getFirst();
        assertThat(result.disposals()).hasSize(1);
        assertThat(sale.quantity()).isEqualByComparingTo("6");
        assertThat(sale.matches()).extracting(Match::rule).containsExactly(Rule.SAME_DAY, Rule.POOL);
        assertThat(sale.gain()).isEqualByComparingTo("43"); // 90 - 30 - 15 - 2
    }

    @Test
    void noPennyOrShareIsLostWhateverIsTraded() {
        for (long seed = 1; seed <= 300; seed++) {
            Random random = new Random(seed);
            LocalDate date = LocalDate.of(2025, 1, 1);
            BigDecimal owned = BigDecimal.ZERO;
            BigDecimal spent = BigDecimal.ZERO;
            List<Trade> trades = new ArrayList<>();
            for (int i = 0; i < 60; i++) {
                date = date.plusDays(random.nextInt(12));
                BigDecimal quantity = BigDecimal.valueOf(random.nextInt(1, 90_000), 4);
                BigDecimal value = BigDecimal.valueOf(random.nextInt(1, 900_000), 3);
                boolean buy = random.nextBoolean() || owned.compareTo(quantity) < 0;
                owned = buy ? owned.add(quantity) : owned.subtract(quantity);
                if (buy) spent = spent.add(value).add(BigDecimal.ONE);
                trades.add(new Trade(buy, date, quantity, value, BigDecimal.ONE));
            }

            Result result = CapitalGains.of(trades);

            BigDecimal costs = result.poolCost();
            for (Disposal d : result.disposals()) {
                assertThat(d.matches().stream().map(Match::quantity).reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo(d.quantity());
                costs = d.matches().stream().map(Match::cost).reduce(costs, BigDecimal::add);
            }
            assertThat(result.poolQuantity()).as("seed %d", seed).isEqualByComparingTo(owned);
            assertThat(costs.subtract(spent).abs()).as("seed %d", seed).isLessThan(new BigDecimal("0.0000000001"));
        }
    }

    @Test
    void sellingMoreThanWasBoughtIsAnErrorNotAGuess() {
        assertThatThrownBy(() -> CapitalGains.of(List.of(buy("2026-05-01", "1", "10", "0"), sell("2026-07-01", "2", "30", "0"))))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theTaxYearStartsOnTheSixthOfApril() {
        assertThat(TaxYear.of(LocalDate.of(2026, 4, 5)).label()).isEqualTo("2025-26");
        assertThat(TaxYear.of(LocalDate.of(2026, 4, 6)).label()).isEqualTo("2026-27");
        assertThat(TaxYear.parse("2099-00").to()).isEqualTo(LocalDate.of(2100, 4, 5));
        for (String wrong : new String[]{"2026", "2026-28", "26-27", "", "2026-27x"}) {
            assertThatThrownBy(() -> TaxYear.parse(wrong)).isInstanceOf(InvalidRequestException.class);
        }
    }
}
