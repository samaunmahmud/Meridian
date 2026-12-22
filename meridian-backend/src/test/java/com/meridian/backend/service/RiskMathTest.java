package com.meridian.backend.service;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class RiskMathTest {

    private static final double[] DAILY = {0.02, -0.01, 0.03, -0.02, 0.01};

    private static List<Instant> times(int n) {
        return IntStream.range(0, n).mapToObj(i -> Instant.ofEpochSecond(i * 60L)).toList();
    }

    @Test
    void drawdownIsTheDeepestFallFromAHighNotTheBiggestDropFromTheStart() {
        List<Instant> t = times(7);
        RiskMath.Drawdown d = RiskMath.drawdown(t, new double[]{1.0, 1.2, 1.1, 1.5, 1.2, 1.5, 1.35});

        assertThat(d.maxPercent()).isCloseTo(-20, within(1e-9)); // 1.5 to 1.2, though 1.2 is still above the start
        assertThat(d.peakAt()).isEqualTo(t.get(3));
        assertThat(d.troughAt()).isEqualTo(t.get(4));
        assertThat(d.recoveredAt()).isEqualTo(t.get(5));
        assertThat(d.currentPercent()).isCloseTo(-10, within(1e-9));
        assertThat(d.series()).hasSize(7);
    }

    @Test
    void aFallThatHasNotBeenWonBackHasNoRecoveryDate() {
        RiskMath.Drawdown d = RiskMath.drawdown(times(3), new double[]{1.0, 0.5, 0.9});
        assertThat(d.maxPercent()).isCloseTo(-50, within(1e-9));
        assertThat(d.recoveredAt()).isNull();
        assertThat(d.currentPercent()).isCloseTo(-10, within(1e-9));
    }

    @Test
    void aValueThatOnlyRisesHasNoDrawdown() {
        RiskMath.Drawdown d = RiskMath.drawdown(times(3), new double[]{1.0, 1.1, 1.1});
        assertThat(d.maxPercent()).isZero();
        assertThat(d.peakAt()).isNull();
        assertThat(d.troughAt()).isNull();
        assertThat(RiskMath.drawdown(times(1), new double[]{1.0})).isNull();
    }

    // Expected values worked out separately with NumPy.
    @Test
    void ratiosMatchValuesWorkedOutIndependently() {
        assertThat(RiskMath.annualVolatility(DAILY)).isCloseTo(0.3291808014, within(1e-9));
        assertThat(RiskMath.sharpe(DAILY, 0)).isCloseTo(4.5932204844, within(1e-9));
        assertThat(RiskMath.sharpe(DAILY, 0.05)).isCloseTo(4.4413282726, within(1e-9));
        assertThat(RiskMath.sortino(DAILY, 0)).isCloseTo(9.5247047198, within(1e-9));
        assertThat(RiskMath.sortino(DAILY, 0.05)).isCloseTo(9.1013145271, within(1e-9));
        assertThat(RiskMath.beta(DAILY, new double[]{0.01, 0.0, 0.02, -0.02, 0.0})).isCloseTo(1.2954545455, within(1e-9));
    }

    @Test
    void aFigureThatCannotBeWorkedOutIsNullNotZero() {
        double[] flat = {0.01, 0.01, 0.01};
        assertThat(RiskMath.annualVolatility(new double[]{0.01})).isNull();
        assertThat(RiskMath.sharpe(flat, 0)).isNull();              // never moved: nothing to divide by
        assertThat(RiskMath.sortino(flat, 0)).isNull();             // never lost
        assertThat(RiskMath.beta(DAILY, new double[5])).isNull();   // the benchmark never moved
        assertThatThrownBy(() -> RiskMath.beta(DAILY, flat)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void effectiveHoldingsSeesThroughALongTailOfSmallPositions() {
        assertThat(RiskMath.effectiveHoldings(new double[]{100, 100, 100, 100})).isCloseTo(4, within(1e-9));
        assertThat(RiskMath.effectiveHoldings(new double[]{90, 2, 2, 2, 2, 2})).isBetween(1.2, 1.3);
        assertThat(RiskMath.effectiveHoldings(new double[0])).isNull();
    }
}
