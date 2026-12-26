package com.meridian.backend.service;

import com.meridian.backend.TailFixture;
import org.junit.jupiter.api.Test;

import java.util.Properties;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * The tail figures are checked against numbers this code did not produce. `tools/tail_risk_reference.py` works the
 * same definitions out again in numpy and scipy, writes them to `expected.properties`, and CI reruns it on every push,
 * so if the Java and the reference ever drift apart the build says which figure moved. The rest of the tests here are
 * about the things a second implementation cannot catch: the shape of the answer, what happens at the edges, and
 * whether a bad forecast is actually caught. The worked example is shared with the browser demo's copy of the same
 * arithmetic (see `tailRisk.test.js`): one fixture, three implementations.
 */
class TailRiskTest {

    private static final double TAIL = TailRisk.BASEL_TAIL;
    private static final Properties EXPECTED = TailFixture.expected();
    private static final double[] RETURNS = TailFixture.returns();

    private static double expected(String key) {
        String value = EXPECTED.getProperty(key);
        assertThat(value).as("expected.properties is missing %s", key).isNotNull();
        return Double.parseDouble(value);
    }

    @Test
    void theFixtureIsTheOneTheReferenceMeasured() {
        assertThat(RETURNS).hasSize((int) expected("returns"));
        assertThat(TAIL).isEqualTo(expected("tail"), within(1e-15));
        assertThat(RiskService.TAIL_WINDOW).isEqualTo((int) expected("window"));
    }

    @Test
    void varAndShortfallMatchTheIndependentReference() {
        TailRisk.Estimate observed = TailRisk.historical(RETURNS, TAIL);
        TailRisk.Estimate normal = TailRisk.gaussian(RETURNS, TAIL);

        assertThat(observed.valueAtRisk()).isEqualTo(expected("historical.var"), within(1e-12));
        assertThat(observed.expectedShortfall()).isEqualTo(expected("historical.es"), within(1e-12));
        assertThat(normal.valueAtRisk()).isEqualTo(expected("normal.var"), within(1e-12));
        assertThat(normal.expectedShortfall()).isEqualTo(expected("normal.es"), within(1e-12));
        assertThat(TailRisk.scaleOverDays(observed.expectedShortfall(), 10))
                .isEqualTo(expected("historical.es.tenDay"), within(1e-12));
    }

    @Test
    void theBacktestMatchesTheIndependentReference() {
        TailRisk.Backtest b = TailRisk.backtest(RETURNS, TAIL, RiskService.TAIL_WINDOW);

        assertThat(b.days()).isEqualTo((int) expected("backtest.days"));
        assertThat(b.breaches()).isEqualTo((int) expected("backtest.breaches"));
        assertThat(b.expectedBreaches()).isEqualTo(expected("backtest.expected"), within(1e-12));
        assertThat(b.kupiecLr()).isEqualTo(expected("backtest.kupiec"), within(1e-12));
        assertThat(b.independenceLr()).isEqualTo(expected("backtest.independence"), within(1e-12));
        assertThat(b.esZ2()).isEqualTo(expected("backtest.z2"), within(1e-12));
        // This fixture is a well-behaved forecast on fat-tailed days: the count, the clustering and the depth all pass.
        assertThat(b.anyRejected()).isFalse();
    }

    @Test
    void theThresholdsAreTheOnesTheTablesGive() {
        assertThat(TailRisk.CHI2_1DOF_5PCT).isEqualTo(expected("chi2.1dof.5pct"), within(1e-12));
        assertThat(TailRisk.CHI2_2DOF_5PCT).isEqualTo(expected("chi2.2dof.5pct"), within(1e-12));
        assertThat(TailRisk.inverseNormalCdf(TAIL)).isEqualTo(expected("normal.inverse.025"), within(1e-12));
    }

    @Test
    void theBellCurveUnderstatesAFatTail() {
        TailRisk.Estimate observed = TailRisk.historical(RETURNS, TAIL);
        TailRisk.Estimate normal = TailRisk.gaussian(RETURNS, TAIL);

        // The whole point of showing both: on days drawn from a fat-tailed distribution the bell curve is too kind.
        assertThat(observed.expectedShortfall()).isGreaterThan(normal.expectedShortfall());
        assertThat(observed.expectedShortfall() / normal.expectedShortfall()).isGreaterThan(1.2);
        // And a shortfall is always at least as deep as the loss its tail starts at, whichever way it is worked out.
        assertThat(observed.expectedShortfall()).isGreaterThanOrEqualTo(observed.valueAtRisk());
        assertThat(normal.expectedShortfall()).isGreaterThan(normal.valueAtRisk());
    }

    @Test
    void onBellCurveDaysTheTwoAgree() {
        Random random = new Random(11);
        double[] daily = new double[200_000];
        for (int i = 0; i < daily.length; i++) daily[i] = random.nextGaussian() * 0.01;

        TailRisk.Estimate observed = TailRisk.historical(daily, TAIL);
        TailRisk.Estimate normal = TailRisk.gaussian(daily, TAIL);

        // Measured and assumed should meet when the days really are a bell curve; 1% of each other at this many days.
        assertThat(observed.expectedShortfall()).isCloseTo(normal.expectedShortfall(),
                within(0.01 * normal.expectedShortfall()));
        assertThat(observed.valueAtRisk()).isCloseTo(normal.valueAtRisk(), within(0.01 * normal.valueAtRisk()));
    }

    @Test
    void aForecastThatIsFarTooSmallIsCaughtByEveryTest() {
        // Quiet for a long while, then a run of much bigger falls: the window forecasts from the quiet and is wrong.
        Random random = new Random(3);
        double[] daily = new double[400];
        for (int i = 0; i < daily.length; i++) {
            daily[i] = i < 300 ? random.nextGaussian() * 0.002 : random.nextGaussian() * 0.002 - 0.03;
        }

        TailRisk.Backtest b = TailRisk.backtest(daily, TAIL, 250);

        assertThat(b.breaches()).isGreaterThan((int) (b.expectedBreaches() * 3));
        assertThat(b.countRejected()).isTrue();     // far more breaches than 2.5% of days
        assertThat(b.clusteringRejected()).isTrue(); // and they arrived together, not spread out
        assertThat(b.shortfallRejected()).isTrue();  // and they were deeper than the shortfall claimed
        assertThat(b.anyRejected()).isTrue();
    }

    @Test
    void breachesThatArriveTogetherAreToldApartFromBreachesThatDoNot() {
        int[] clustered = new int[200];
        int[] spread = new int[200];
        for (int i = 0; i < 5; i++) clustered[100 + i] = 1;
        for (int i = 0; i < 5; i++) spread[i * 37] = 1;

        assertThat(TailRisk.independenceLr(clustered)).isGreaterThan(TailRisk.CHI2_1DOF_5PCT);
        assertThat(TailRisk.independenceLr(spread)).isLessThan(TailRisk.CHI2_1DOF_5PCT);
        // Nothing breached, so there is nothing to say about whether breaches clump.
        assertThat(TailRisk.independenceLr(new int[200])).isZero();
    }

    @Test
    void theCountTestIsSurprisedBothWays() {
        // 2.5% of 400 days is 10 breaches.
        assertThat(TailRisk.kupiecLr(400, 10, TAIL)).isLessThan(TailRisk.CHI2_1DOF_5PCT);
        assertThat(TailRisk.kupiecLr(400, 25, TAIL)).isGreaterThan(TailRisk.CHI2_1DOF_5PCT); // too many
        assertThat(TailRisk.kupiecLr(400, 0, TAIL)).isGreaterThan(TailRisk.CHI2_1DOF_5PCT);  // none at all
        assertThat(TailRisk.kupiecLr(400, 0, TAIL)).isEqualTo(-2 * 400 * Math.log(1 - TAIL), within(1e-12));
        assertThatThrownBy(() -> TailRisk.kupiecLr(10, 11, TAIL)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void tooFewDaysIsAnEmptyAnswerRatherThanAConfidentOne() {
        double[] thirtyNine = new double[39];
        for (int i = 0; i < thirtyNine.length; i++) thirtyNine[i] = (i % 7 - 3) / 100.0;

        // floor(39 * 2.5%) is 0: there is no tail to average, so there is no figure.
        assertThat(TailRisk.historical(thirtyNine, TAIL)).isNull();
        assertThat(TailRisk.historical(new double[]{0.01}, TAIL)).isNull();
        assertThat(TailRisk.gaussian(new double[]{0.01}, TAIL)).isNull();
        // A day that never moved has no spread to fit a bell curve to, which is not the same as no risk.
        assertThat(TailRisk.gaussian(new double[]{0.01, 0.01, 0.01}, TAIL)).isNull();
        // Not enough days to forecast even one day it has not seen.
        assertThat(TailRisk.backtest(new double[300], TAIL, 300)).isNull();
        assertThat(TailRisk.backtest(new double[300], TAIL, 20)).isNull(); // a 20-day window has no tail of its own
    }

    @Test
    void aWindowThatNeverBreachesHasNoShortfallToJudge() {
        double[] daily = new double[400];
        for (int i = 0; i < daily.length; i++) daily[i] = i < 300 ? -0.05 + i * 1e-6 : 0.01;

        TailRisk.Backtest b = TailRisk.backtest(daily, TAIL, 250);

        assertThat(b.breaches()).isZero();
        assertThat(b.esZ2()).isNull(); // Z2 averages over breach days; with none there is nothing to average
        assertThat(b.shortfallRejected()).isFalse();
        assertThat(b.countRejected()).isTrue(); // but never breaching at all is itself suspicious
    }

    @Test
    void theQuantileSitsBetweenTheDaysEitherSideOfIt() {
        double[] sorted = {-0.04, -0.02, 0.00, 0.01, 0.05};

        assertThat(TailRisk.quantile(sorted, 0)).isEqualTo(-0.04);
        assertThat(TailRisk.quantile(sorted, 1)).isEqualTo(0.05);
        assertThat(TailRisk.quantile(sorted, 0.5)).isEqualTo(0.00);
        assertThat(TailRisk.quantile(sorted, 0.25)).isEqualTo(-0.02, within(1e-15));
        assertThat(TailRisk.quantile(sorted, 0.125)).isEqualTo(-0.03, within(1e-15)); // halfway between the first two
        assertThat(TailRisk.quantile(new double[]{0.07}, 0.3)).isEqualTo(0.07);
    }

    @Test
    void theNormalCurveIsItsOwnInverse() {
        for (double p : new double[]{1e-10, 1e-4, 0.01, 0.025, 0.2, 0.5, 0.8, 0.975, 0.99, 1 - 1e-10}) {
            double x = TailRisk.inverseNormalCdf(p);
            assertThat(TailRisk.normalCdf(x)).as("round trip at p=%s", p).isEqualTo(p, within(1e-12 * Math.max(p, 1e-6)));
        }
        assertThat(TailRisk.normalCdf(0)).isEqualTo(0.5, within(1e-15));
        assertThat(TailRisk.inverseNormalCdf(0.5)).isEqualTo(0, within(1e-12));
        assertThatThrownBy(() -> TailRisk.inverseNormalCdf(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TailRisk.inverseNormalCdf(1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aTailOutsideItsRangeIsRefused() {
        assertThatThrownBy(() -> TailRisk.historical(RETURNS, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TailRisk.historical(RETURNS, 0.5)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TailRisk.gaussian(RETURNS, -0.1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TailRisk.scaleOverDays(0.02, 0)).isInstanceOf(IllegalArgumentException.class);
    }
}
