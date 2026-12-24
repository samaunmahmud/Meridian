package com.meridian.backend.service.behaviour;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.offset;

/**
 * The two significance tests, checked against SciPy and statsmodels.
 *
 * <p>The z and U statistics are compared exactly. The p-values come through an error-function
 * approximation whose absolute error is about 1.5e-7, so they are compared to that.
 */
class StatsTest {

    @ParameterizedTest(name = "{0}/{1} against {2}/{3}")
    @CsvSource({
            //  a,  nA,   b,  nB,              z,                p   (statsmodels proportions_ztest)
            " 48, 120,  19,  95,  3.1443681767,  0.0016644588",
            " 30,  50,  25,  50,  1.0050378153,  0.3148786413",
            "  5,   9,   4,   7, -0.0634920635,  0.9493746789",
            "100, 200, 100, 200,  0.0000000000,  1.0000000000",
            "  0,  10,  10,  10, -4.4721359550,  0.0000077442",
    })
    void theProportionTestAgreesWithStatsmodels(int a, int nA, int b, int nB, double z, double p) {
        Stats.Test test = Stats.twoProportions(a, nA, b, nB);

        assertThat(test.statistic()).isCloseTo(z, offset(1e-9));
        assertThat(test.pValue()).isCloseTo(p, offset(2e-7));
    }

    @Test
    void theMannWhitneyTestAgreesWithScipyIncludingItsTieAndContinuityCorrections() {
        double[] winners = {1.2, 0.5, 3.1, 0.8, 2.2, 1.0, 0.4, 6.0, 1.5, 0.9};
        double[] losers = {5.0, 12.0, 3.1, 8.5, 20.0, 4.4, 9.1, 3.1, 15.0, 7.2, 2.0, 11.0};

        Stats.Test test = Stats.mannWhitney(winners, losers);

        // scipy.stats.mannwhitneyu(w, l, alternative='two-sided', method='asymptotic')
        assertThat(test.statistic()).isCloseTo(8.0, offset(1e-9));
        assertThat(test.pValue()).isCloseTo(0.0006747195, offset(2e-7));
        assertThat(test.significant()).isTrue();
    }

    @Test
    void heavilyTiedSamplesGetTheTieCorrectedVarianceScipyUses() {
        Stats.Test test = Stats.mannWhitney(new double[]{1, 1, 1, 2, 2}, new double[]{2, 2, 3, 3, 3});

        assertThat(test.statistic()).isCloseTo(2.0, offset(1e-9));
        assertThat(test.pValue()).isCloseTo(0.0268884541, offset(2e-7));
    }

    @Test
    void twoIdenticalSamplesAreNotADifference() {
        Stats.Test test = Stats.mannWhitney(new double[]{1, 2, 3, 4, 5}, new double[]{1, 2, 3, 4, 5});

        assertThat(test.pValue()).isEqualTo(1.0);
        assertThat(test.significant()).isFalse();
    }

    @Test
    void anEmptySampleIsNotASignificantResult() {
        assertThat(Stats.mannWhitney(new double[]{}, new double[]{1, 2}).significant()).isFalse();
        assertThat(Stats.twoProportions(0, 0, 3, 10).significant()).isFalse();
        assertThat(Stats.twoProportions(5, 5, 5, 5).pValue()).isEqualTo(1.0);
    }

    @Test
    void theMedianAveragesTheMiddleTwoOfAnEvenSample() {
        assertThat(Stats.median(new double[]{3, 1, 4, 2})).isEqualTo(2.5);
        assertThat(Stats.median(new double[]{3, 1, 2})).isEqualTo(2.0);
        assertThat(Stats.median(new double[]{})).isNaN();
    }

    @ParameterizedTest
    @CsvSource({"0, 0.500000000", "0.5, 0.691462461", "1.0, 0.841344746", "1.96, 0.975002105",
            "2.5, 0.993790335", "3.0, 0.998650102", "-1.3, 0.096800485"})
    void theNormalCdfIsGoodToTheApproximationsStatedError(double z, double expected) {
        assertThat(Stats.normalCdf(z)).isCloseTo(expected, offset(2e-7));
    }
}
