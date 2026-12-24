package com.meridian.backend.service.behaviour;

import com.meridian.backend.service.behaviour.TradingMirror.Closed;
import com.meridian.backend.service.behaviour.TradingMirror.Disposition;
import com.meridian.backend.service.behaviour.TradingMirror.Fill;
import com.meridian.backend.service.behaviour.TradingMirror.HoldTimes;
import com.meridian.backend.service.behaviour.TradingMirror.Report;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Random;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.offset;

/**
 * The behaviour arithmetic, checked against an independent implementation rather than itself.
 *
 * <p>{@code trading-mirror-example.json} holds a synthetic trade log for a trader given a
 * deliberate disposition effect — an 18% chance of selling a position that is up on any day, 4%
 * when it is down — together with every figure a separate Python implementation of Odean's method
 * produced from it, using statsmodels for the proportion test and SciPy for Mann-Whitney. A change
 * here that quietly alters the maths fails rather than re-baselining itself.
 */
class TradingMirrorTest {

    private static JsonNode example() {
        try (InputStream file = TradingMirrorTest.class.getResourceAsStream("/trading-mirror-example.json")) {
            return JsonMapper.builder().build().readTree(file);
        } catch (Exception cannotRead) {
            throw new IllegalStateException("trading-mirror-example.json is missing", cannotRead);
        }
    }

    private static List<Fill> fills(JsonNode root) {
        List<Fill> fills = new ArrayList<>();
        for (JsonNode fill : root.get("fills")) {
            fills.add(new Fill(day(fill.get("at").asString()), fill.get("symbol").asString(),
                    fill.get("buy").asBoolean(), fill.get("quantity").asDouble(), fill.get("price").asDouble()));
        }
        return fills;
    }

    /** The fixture lists the trading days once and each symbol's closes against them, in order. */
    private static Map<String, NavigableMap<LocalDate, Double>> closes(JsonNode root) {
        List<LocalDate> days = new ArrayList<>();
        for (JsonNode day : root.get("days")) {
            days.add(LocalDate.parse(day.asString()));
        }
        Map<String, NavigableMap<LocalDate, Double>> closes = new HashMap<>();
        for (JsonNode name : root.get("symbols")) {
            String symbol = name.asString();
            JsonNode prices = root.get("closes").get(symbol);
            NavigableMap<LocalDate, Double> series = new TreeMap<>();
            for (int i = 0; i < days.size(); i++) {
                series.put(days.get(i), prices.get(i).asDouble());
            }
            closes.put(symbol, series);
        }
        return closes;
    }

    private static Instant day(String iso) {
        return LocalDate.parse(iso).atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    private static Fill buy(String day, String symbol, double quantity, double price) {
        return new Fill(day(day), symbol, true, quantity, price);
    }

    private static Fill sell(String day, String symbol, double quantity, double price) {
        return new Fill(day(day), symbol, false, quantity, price);
    }

    // ------------------------------------------------------------------ against Python

    @Test
    void everyFigureMatchesTheIndependentImplementationOnTheSameTradeLog() {
        JsonNode root = example();
        JsonNode want = root.get("expected");

        Report report = TradingMirror.of(fills(root), closes(root));
        Disposition disposition = report.disposition();

        assertThat(disposition.gainsRealised()).isEqualTo(want.get("gainsRealised").asInt());
        assertThat(disposition.gainsAvailable()).isEqualTo(want.get("gainsAvailable").asInt());
        assertThat(disposition.lossesRealised()).isEqualTo(want.get("lossesRealised").asInt());
        assertThat(disposition.lossesAvailable()).isEqualTo(want.get("lossesAvailable").asInt());
        assertThat(disposition.saleDays()).isEqualTo(want.get("saleDays").asInt());
        assertThat(disposition.pgr()).isCloseTo(want.get("pgr").asDouble(), offset(1e-9));
        assertThat(disposition.plr()).isCloseTo(want.get("plr").asDouble(), offset(1e-9));
        assertThat(disposition.ratio()).isCloseTo(want.get("dispositionRatio").asDouble(), offset(1e-9));
        assertThat(disposition.test().statistic()).isCloseTo(want.get("dispositionZ").asDouble(), offset(1e-7));
        // The p-value runs through an error-function approximation good to about 1.5e-7, so it is
        // compared to that and not to the last decimal place.
        assertThat(disposition.test().pValue()).isCloseTo(want.get("dispositionP").asDouble(), offset(2e-7));

        HoldTimes holdTimes = report.holdTimes();
        assertThat(report.closedPositions()).isEqualTo(want.get("closedPositions").asInt());
        assertThat(holdTimes.winners()).isEqualTo(want.get("winners").asInt());
        assertThat(holdTimes.losers()).isEqualTo(want.get("losers").asInt());
        assertThat(holdTimes.medianWinnerHours()).isCloseTo(want.get("medianWinnerHours").asDouble(), offset(1e-9));
        assertThat(holdTimes.medianLoserHours()).isCloseTo(want.get("medianLoserHours").asDouble(), offset(1e-9));
        assertThat(holdTimes.ratio()).isCloseTo(want.get("holdRatio").asDouble(), offset(1e-9));
        assertThat(holdTimes.test().statistic()).isCloseTo(want.get("holdU").asDouble(), offset(1e-9));
        assertThat(holdTimes.test().pValue()).isCloseTo(want.get("holdP").asDouble(), offset(2e-7));

        assertThat(report.whatHappenedNext().soldWinners()).isEqualTo(want.get("soldWinners").asInt());
        assertThat(report.whatHappenedNext().soldWinnersReturn())
                .isCloseTo(want.get("soldWinnersReturn").asDouble(), offset(1e-9));
        assertThat(report.whatHappenedNext().keptLosers()).isEqualTo(want.get("keptLosers").asInt());

        assertThat(report.activity().fills()).isEqualTo(want.get("fillCount").asInt());
        assertThat(report.activity().daysActive()).isCloseTo(want.get("daysActive").asDouble(), offset(1e-9));
        assertThat(report.activity().turnover()).isCloseTo(want.get("turnover").asDouble(), offset(1e-9));
        assertThat(report.activity().heldValue()).isCloseTo(want.get("firstBasketHeld").asDouble(), offset(1e-9));
    }

    @Test
    void theTraderBuiltWithTheBiasIsToldHeHasItAndWhichDirectionItRuns() {
        JsonNode root = example();

        Report report = TradingMirror.of(fills(root), closes(root));

        assertThat(report.disposition().ratio()).isGreaterThan(1);
        assertThat(report.disposition().test().significant()).isTrue();
        assertThat(report.disposition().summary()).contains("times as readily as a loss", "Odean found 1.51");
        assertThat(report.headline()).contains("you take gains more readily than losses");
        assertThat(report.limitation()).contains("cannot make a loss hurt");
    }

    // ------------------------------------------------------------------ the maths, case by case

    @Test
    void odeanCountsWhatWasTakenOutOfWhatWasThereToTake() {
        // Two positions, one up and one down, and only the winner is sold. That is one gain taken
        // out of one available, and nought losses taken out of one: the maximum possible bias.
        Map<String, NavigableMap<LocalDate, Double>> closes = Map.of(
                "UP", new TreeMap<>(Map.of(LocalDate.parse("2026-03-02"), 120.0)),
                "DOWN", new TreeMap<>(Map.of(LocalDate.parse("2026-03-02"), 80.0)));

        Disposition disposition = TradingMirror.disposition(List.of(
                buy("2026-03-01", "UP", 10, 100),
                buy("2026-03-01", "DOWN", 10, 100),
                sell("2026-03-02", "UP", 10, 120)), closes);

        assertThat(disposition.gainsRealised()).isEqualTo(1);
        assertThat(disposition.gainsAvailable()).isEqualTo(1);
        assertThat(disposition.lossesRealised()).isZero();
        assertThat(disposition.lossesAvailable()).isEqualTo(1);
        assertThat(disposition.pgr()).isEqualTo(1.0);
        assertThat(disposition.plr()).isEqualTo(0.0);
    }

    @Test
    void daysWithNoSaleAreNotCountedBecauseNothingWasBeingChosenBetween() {
        // Odean's method looks only at days the investor sold. A year of holding quietly would
        // otherwise bury the handful of decisions in thousands of paper observations.
        NavigableMap<LocalDate, Double> flat = new TreeMap<>();
        for (int d = 1; d <= 20; d++) {
            flat.put(LocalDate.parse("2026-03-" + String.format("%02d", d)), 120.0);
        }
        Map<String, NavigableMap<LocalDate, Double>> closes = Map.of("A", flat, "B", flat);

        Disposition disposition = TradingMirror.disposition(List.of(
                buy("2026-03-01", "A", 10, 100),
                buy("2026-03-01", "B", 10, 100),
                sell("2026-03-20", "A", 10, 120)), closes);

        assertThat(disposition.saleDays()).isEqualTo(1);
        assertThat(disposition.gainsAvailable()).isEqualTo(2); // the one sold, and the one kept
    }

    @Test
    void sellingExactlyAtCostIsNeitherAGainNorALoss() {
        Disposition disposition = TradingMirror.disposition(List.of(
                buy("2026-03-01", "A", 10, 100),
                sell("2026-03-02", "A", 10, 100)), Map.of());

        assertThat(disposition.gainsRealised()).isZero();
        assertThat(disposition.lossesRealised()).isZero();
    }

    @Test
    void aPositionWithNoPriceOnTheDayIsLeftOutRatherThanGuessedEitherWay() {
        // Counting it as a paper gain would flatter the trader; as a paper loss, damn him. It is
        // neither: we simply do not know what it was worth.
        Disposition disposition = TradingMirror.disposition(List.of(
                buy("2026-03-01", "A", 10, 100),
                buy("2026-03-01", "NOPRICE", 10, 100),
                sell("2026-03-02", "A", 10, 120)), Map.of());

        assertThat(disposition.gainsAvailable()).isEqualTo(1);
        assertThat(disposition.lossesAvailable()).isZero();
    }

    @Test
    void lotsAreMatchedOldestFirstSoAHoldingPeriodMeansWhatItSays() {
        List<Closed> closed = TradingMirror.match(List.of(
                buy("2026-01-05", "A", 10, 100),
                buy("2026-02-05", "A", 10, 110),
                sell("2026-03-05", "A", 15, 130)));

        assertThat(closed).hasSize(2);
        assertThat(closed.get(0).quantity()).isEqualTo(10);
        assertThat(closed.get(0).buyPrice()).isEqualTo(100);
        assertThat(closed.get(0).bought()).isEqualTo(day("2026-01-05"));
        assertThat(closed.get(1).quantity()).isEqualTo(5);
        assertThat(closed.get(1).buyPrice()).isEqualTo(110);
    }

    @Test
    void aSellWithNothingOpenBehindItIsLeftOutRatherThanInventedAsALot() {
        // A short, or a gap in the log. Either way there is no purchase to measure it against,
        // and inventing one bought at zero would report an infinite gain.
        assertThat(TradingMirror.match(List.of(sell("2026-03-05", "A", 10, 130)))).isEmpty();
    }

    @Test
    void aTraderWithNoBiasIsToldSoRatherThanHavingOneFoundForHim() {
        // The test that matters most: a report that finds a problem in everyone is worthless.
        Random random = new Random(99);
        List<Fill> fills = new ArrayList<>();
        Map<String, NavigableMap<LocalDate, Double>> closes = new HashMap<>();
        for (int symbol = 0; symbol < 6; symbol++) {
            String name = "S" + symbol;
            NavigableMap<LocalDate, Double> series = new TreeMap<>();
            double price = 100;
            for (int d = 0; d < 300; d++) {
                price *= Math.exp(random.nextGaussian() * 0.015);
                series.put(LocalDate.parse("2026-01-01").plusDays(d), price);
            }
            closes.put(name, series);
        }
        // Buys and sells scattered without regard to whether the position is up or down.
        for (int d = 0; d < 300; d += 3) {
            LocalDate when = LocalDate.parse("2026-01-01").plusDays(d);
            String name = "S" + random.nextInt(6);
            boolean buying = d % 6 == 0;
            fills.add(new Fill(when.atStartOfDay(ZoneOffset.UTC).toInstant(), name, buying, 10,
                    closes.get(name).get(when)));
        }

        Report report = TradingMirror.of(fills, closes);

        assertThat(report.disposition().test().significant()).isFalse();
        assertThat(report.headline()).doesNotContain("you take gains more readily");
    }

    @Test
    void aShortRecordIsToldItIsShortRatherThanGivenAVerdict() {
        Report report = TradingMirror.of(List.of(
                buy("2026-03-01", "A", 10, 100),
                sell("2026-03-02", "A", 10, 120)), Map.of());

        assertThat(report.headline()).contains("nothing", "worth acting on yet");
        assertThat(report.disposition().summary()).contains("Not enough selling yet");
    }

    @Test
    void anEmptyLogSaysSoAndDoesNotDivideByAnything() {
        Report report = TradingMirror.of(List.of(), Map.of());

        assertThat(report.closedPositions()).isZero();
        assertThat(report.activity().summary()).contains("No trades yet");
        assertThat(report.disposition().ratio()).isNaN();
    }

    @Test
    void sellingOnlyWinnersAndNeverALossIsReportedAsTheStrongerVersionNotAsNoResult() {
        // PLR is zero, so the ratio is undefined. Saying nothing here would hide the most extreme
        // case of the very thing being measured.
        NavigableMap<LocalDate, Double> down = new TreeMap<>();
        NavigableMap<LocalDate, Double> up = new TreeMap<>();
        List<Fill> fills = new ArrayList<>();
        fills.add(buy("2026-03-01", "DOWN", 10, 100));
        down.put(LocalDate.parse("2026-03-01"), 80.0);
        up.put(LocalDate.parse("2026-03-01"), 120.0);
        // Bought one day and sold the next, twelve times over: a position has to exist before it
        // can be chosen over, so a same-day round trip would not be a decision about anything.
        for (int d = 1; d <= 24; d += 2) {
            LocalDate bought = LocalDate.parse("2026-03-01").plusDays(d);
            LocalDate sold = bought.plusDays(1);
            down.put(bought, 80.0);
            down.put(sold, 80.0);
            up.put(bought, 120.0);
            up.put(sold, 120.0);
            fills.add(buy(bought.toString(), "UP", 10, 100));
            fills.add(sell(sold.toString(), "UP", 10, 120));
        }

        Disposition disposition = TradingMirror.disposition(fills, Map.of("UP", up, "DOWN", down));

        assertThat(disposition.lossesRealised()).isZero();
        assertThat(disposition.ratio()).isNaN();
        assertThat(disposition.summary()).contains("never took a loss", "stronger version");
    }

    @Test
    void theFollowUpReturnIsRefusedWhenThereIsNotEnoughHistoryAfterTheTrade() {
        NavigableMap<LocalDate, Double> series = new TreeMap<>();
        for (int d = 0; d < 10; d++) {
            series.put(LocalDate.parse("2026-03-01").plusDays(d), 100.0 + d);
        }

        assertThat(TradingMirror.returnOver(Map.of("A", series), "A", LocalDate.parse("2026-03-01"), 63)).isNull();
        assertThat(TradingMirror.returnOver(Map.of("A", series), "A", LocalDate.parse("2026-03-01"), 5))
                .isCloseTo(0.05, offset(1e-12));
    }

    @Test
    void aPriceIsTakenFromTheLastDayThatHasOneRatherThanSkippedOnAWeekend() {
        NavigableMap<LocalDate, Double> series = new TreeMap<>();
        series.put(LocalDate.parse("2026-03-06"), 101.0);   // a Friday

        assertThat(TradingMirror.priceOn(Map.of("A", series), "A", LocalDate.parse("2026-03-08"))).isEqualTo(101.0);
        assertThat(TradingMirror.priceOn(Map.of("A", series), "A", LocalDate.parse("2026-03-05"))).isNull();
    }
}
