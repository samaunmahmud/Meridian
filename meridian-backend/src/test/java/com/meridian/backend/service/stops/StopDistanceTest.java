package com.meridian.backend.service.stops;

import com.meridian.backend.service.stops.StopDistance.Bar;
import com.meridian.backend.service.stops.StopDistance.Movement;
import com.meridian.backend.service.stops.StopDistance.Verdict;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * The closed form was checked two ways before anything here was written down: against SciPy
 * evaluating the same expression, and — the one that actually tests the formula rather than the
 * arithmetic — against a Monte Carlo of the random walk itself, written in C and run with
 * increasingly fine sub-steps. The simulation converges on these figures from below, which is
 * exactly what barrier discretisation does, so the formula is the limit the simulation is
 * approaching rather than a number that happens to agree with itself.
 */
class StopDistanceTest {

    /** The erf approximation is good to about 1.5e-7, so figures are held to that and no tighter. */
    private static final double APPROXIMATION = 2e-7;

    private static List<Bar> walk(long seed, int days, double sigma) {
        List<Bar> bars = new ArrayList<>();
        Random random = new Random(seed);
        double price = 100;
        for (int i = 0; i < days; i++) {
            bars.add(new Bar(price * 1.01, price * 0.99, price));
            price *= Math.exp(sigma * random.nextGaussian());
        }
        return bars;
    }

    @ParameterizedTest(name = "a {0} stop at {1} daily vol over {2} days")
    @CsvSource({
            "0.05, 0.020, 20, 0.566322129742",
            "0.10, 0.020, 20, 0.238810011302",
            "0.02, 0.015,  5, 0.546955587585",
            "0.15, 0.025, 60, 0.401332320609",
            "0.08, 0.010, 10, 0.008370252362",
    })
    void theChanceOfTouchingMatchesTheClosedForm(double drop, double sigma, int days, double expected) {
        assertThat(StopDistance.touchChance(drop, sigma, days)).isCloseTo(expected, within(APPROXIMATION));
    }

    @Test
    void theBarrierIsMeasuredInLogsBecauseATenthOffIsNotMinusATenth() {
        // A 10% fall is log(0.9) = -0.1054, not -0.10. Treating it as -0.10 would overstate every
        // figure, and by more the bigger the stop.
        double correct = StopDistance.touchChance(0.10, 0.02, 20);
        double ifItUsedTheFractionDirectly = 2 * StopDistance.normalCdf(-0.10 / (0.02 * Math.sqrt(20)));

        assertThat(correct).isLessThan(ifItUsedTheFractionDirectly);
        assertThat(correct).isCloseTo(0.238810011302, within(APPROXIMATION));
    }

    @Test
    void touchingIsNotTheSameAsFinishingBelowAndTheDifferenceIsAFactorOfTwo() {
        // A stop does not care where the price finishes, only whether it was ever reached. Getting
        // this wrong halves every figure, and it is the commonest way to get it wrong.
        double touch = StopDistance.touchChance(0.05, 0.02, 20);
        double endBelow = StopDistance.normalCdf(Math.log(0.95) / (0.02 * Math.sqrt(20)));

        assertThat(touch).isCloseTo(2 * endBelow, within(APPROXIMATION));
    }

    @Test
    void aStopAtOrAboveThePriceIsCertainToFire() {
        assertThat(StopDistance.touchChance(0, 0.02, 20)).isEqualTo(1);
        assertThat(StopDistance.touchChance(-0.05, 0.02, 20)).isEqualTo(1);
    }

    @Test
    void anUnknownVolatilityGivesNoFigureRatherThanAFalseOne() {
        assertThat(StopDistance.touchChance(0.05, 0, 20)).isNaN();
        assertThat(StopDistance.touchChance(0.05, Double.NaN, 20)).isNaN();
        assertThat(StopDistance.touchChance(0.05, 0.02, 0)).isNaN();
    }

    @Test
    void theStandardDeviationIsTheSampleOneBecauseTheMeanCameFromTheSameData() {
        assertThat(StopDistance.standardDeviation(new double[]{2, 4, 4, 4, 5, 5, 7, 9}))
                .isCloseTo(2.138089935299, within(1e-12));
        assertThat(StopDistance.standardDeviation(new double[]{1})).isNaN();
    }

    @Test
    void theNormalCurveMatchesScipyToTheApproximationsOwnLimit() {
        assertThat(StopDistance.normalCdf(0)).isEqualTo(0.5);
        assertThat(StopDistance.normalCdf(-1)).isCloseTo(0.1586552539, within(APPROXIMATION));
        assertThat(StopDistance.normalCdf(1.96)).isCloseTo(0.9750021049, within(APPROXIMATION));
        assertThat(StopDistance.normalCdf(-3)).isCloseTo(0.0013498980, within(APPROXIMATION));
    }

    @Test
    void theAverageTrueRangeCountsTheGapsBetweenDaysNotJustEachBarsOwnRange() {
        // A share that opens five per cent below yesterday has moved five per cent, whatever its
        // own bar says. Counting only high minus low would miss it entirely.
        List<Bar> bars = List.of(new Bar(11, 9, 10), new Bar(12, 10, 11.5),
                new Bar(11.8, 10.5, 11), new Bar(13, 10.8, 12.8));

        // Ranges: max(2, |12-10|, |10-10|)=2, max(1.3, |11.8-11.5|, |10.5-11.5|)=1.3,
        //         max(2.2, |13-11|, |10.8-11|)=2.2. Mean = 1.8333...
        assertThat(StopDistance.averageTrueRange(bars, 3)).isCloseTo(1.833333333333, within(1e-11));
    }

    @Test
    void aGapDownBeyondTheDaysOwnRangeIsWhatTheTrueRangeIsFor() {
        List<Bar> gapped = List.of(new Bar(100, 99, 100), new Bar(92, 91, 91.5));

        // The bar's own range is 1, but the share fell from 100 to 91: the true range is 9.
        assertThat(StopDistance.averageTrueRange(gapped, 14)).isCloseTo(9.0, within(1e-12));
    }

    @Test
    void movementIsMeasuredFromTheInstrumentsOwnBars() {
        Movement movement = StopDistance.movement(walk(5, 300, 0.02));

        assertThat(movement.bars()).isEqualTo(300);
        assertThat(movement.enough()).isTrue();
        assertThat(movement.dailySigma()).isCloseTo(0.02, within(0.004));
        assertThat(movement.annualSigma()).isCloseTo(movement.dailySigma() * Math.sqrt(252), within(1e-12));
    }

    @Test
    void tooLittleHistorySaysSoRatherThanGuessing() {
        assertThat(StopDistance.movement(walk(1, 20, 0.02)).enough()).isFalse();
        assertThat(StopDistance.movement(List.of()).dailySigma()).isNaN();
        assertThat(StopDistance.movement(List.of(new Bar(1, 1, 1))).dailySigma()).isNaN();
    }

    @Test
    void theHistoricalCountUsesEachDaysLowBecauseAStopIsTouchedIntraday() {
        // A day that dipped and recovered is precisely the day a tight stop is taken out on.
        // Counting closes only would miss every one of them.
        List<Bar> dipped = List.of(
                new Bar(100, 100, 100),
                new Bar(100, 90, 100),   // dipped to 90 and closed back at 100
                new Bar(100, 100, 100));

        assertThat(StopDistance.historicalTouches(dipped, 0.05, 2)).containsExactly(1, 1);
    }

    @Test
    void aRecordShorterThanTheWindowCountsNoWindowsRatherThanOne() {
        assertThat(StopDistance.historicalTouches(walk(1, 10, 0.02), 0.05, 20)).containsExactly(0, 0);
    }

    @Test
    void theVerdictGivesBothAnswersSoTheirDisagreementCanBeRead() {
        List<Bar> bars = walk(5, 300, 0.02);
        double price = bars.get(bars.size() - 1).close();

        Verdict verdict = StopDistance.judge(price, price * 0.95, bars, 20);

        assertThat(verdict.stopFraction()).isCloseTo(0.05, within(1e-12));
        assertThat(verdict.modelChance()).isGreaterThan(0);
        assertThat(verdict.historicalChance()).isGreaterThan(0);
        assertThat(verdict.windows()).isEqualTo(280);
        assertThat(verdict.touched()).isLessThanOrEqualTo(verdict.windows());
        assertThat(verdict.atrMultiple()).isGreaterThan(0);
    }

    @Test
    void aStopMoreLikelyThanNotToBeTouchedIsCalledInsideTheNoise() {
        List<Bar> bars = walk(5, 300, 0.02);
        double price = bars.get(bars.size() - 1).close();

        // Half a per cent away on a share that moves two per cent a day.
        Verdict tight = StopDistance.judge(price, price * 0.995, bars, 20);
        Verdict wide = StopDistance.judge(price, price * 0.70, bars, 20);

        assertThat(tight.insideTheNoise()).isTrue();
        assertThat(tight.verdict()).contains("inside the share's ordinary movement");
        assertThat(wide.insideTheNoise()).isFalse();
        assertThat(wide.verdict()).contains("outside the share's ordinary movement");
    }

    @Test
    void theHistoricalFigureIsTheOneBelievedWhenTheTwoDisagree() {
        // The model has thinner tails than a real share, so where the record says a fall happened
        // more often than the model allows, the record is what the verdict is written from.
        List<Bar> bars = walk(5, 300, 0.02);
        double price = bars.get(bars.size() - 1).close();
        Verdict verdict = StopDistance.judge(price, price * 0.95, bars, 20);

        long fromHistory = Math.round(verdict.historicalChance() * 100);
        assertThat(verdict.verdict()).contains(fromHistory + " of every 100");
    }

    @Test
    void aStopAboveThePriceIsRefusedRatherThanScored() {
        List<Bar> bars = walk(5, 300, 0.02);
        double price = bars.get(bars.size() - 1).close();

        Verdict verdict = StopDistance.judge(price, price * 1.05, bars, 20);

        assertThat(verdict.verdict()).contains("would fire straight away");
    }

    @Test
    void noPriceHistoryGivesNoVerdictRatherThanAConfidentOne() {
        Verdict verdict = StopDistance.judge(100, 95, List.of(), 20);

        assertThat(verdict.verdict()).contains("not enough price history");
        assertThat(verdict.modelChance()).isNaN();
        assertThat(verdict.historicalChance()).isNaN();
    }
}
