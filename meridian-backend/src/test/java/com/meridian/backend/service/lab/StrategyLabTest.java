package com.meridian.backend.service.lab;

import com.meridian.backend.service.lab.Rule.Family;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/** What has to be true of a backtest whatever the prices are, mostly by trying to find prices that break it. */
class StrategyLabTest {

    private static final Set<Family> ALL = EnumSet.allOf(Family.class);

    private static double[] randomPrices(Random random, int days, double drift) {
        double[] closes = new double[days];
        closes[0] = 20 + 200 * random.nextDouble();
        for (int i = 1; i < days; i++) {
            closes[i] = closes[i - 1] * (1 + drift + 0.015 * random.nextGaussian());
        }
        return closes;
    }

    @Test
    void noRuleEverChangesItsMindAboutThePastWhenTheFutureIsTakenAway() {
        // The mistake this hunts for is reading tomorrow's price today. If a rule does, then cutting the
        // history short somewhere has to change an answer it had already given.
        Random random = new Random(11);
        for (int round = 0; round < 40; round++) {
            double[] closes = randomPrices(random, 420, 0);
            int cut = 210 + random.nextInt(200);
            double[] cutShort = Arrays.copyOf(closes, cut);
            for (Rule rule : Rule.grid(ALL)) {
                assertThat(rule.positions(cutShort)).as("%s cut at %d", rule, cut)
                        .containsExactly(Arrays.copyOf(rule.positions(closes), cut));
            }
        }
    }

    @Test
    void aDecisionEarnsTheNextDaysMoveAndNotTheOneItWasMadeOn() {
        double[] closes = {100, 110, 121, 60.5};
        // Bought at the second close, sold at the third: one day's gain, and the crash is missed.
        double[] returns = StrategyLab.returns(closes, new boolean[]{false, true, false, false}, 0, 0.01);

        assertThat(returns).containsExactly(new double[]{0, 0.10 - 0.01, -0.01}, within(1e-12));
    }

    @Test
    void countingInAnotherCurrencyChangesNothing() {
        double[] closes = randomPrices(new Random(5), 800, 0.0003);
        double[] inPence = Arrays.stream(closes).map(c -> c * 137).toArray();
        for (Rule rule : Rule.grid(ALL)) {
            assertThat(rule.positions(inPence)).as("%s", rule).containsExactly(rule.positions(closes));
        }
    }

    @Test
    void aSharePriceThatNeverMovesIsNeverTraded() {
        double[] flat = new double[800];
        Arrays.fill(flat, 33.3);
        StrategyLab.Report report = StrategyLab.run(flat, ALL, 0.0025, 252);

        assertThat(report.scores()).allSatisfy(score -> {
            assertThat(score.trades()).isZero();
            assertThat(score.sharpe()).isZero();
        });
        // Every ordering of nothing is as good as every other.
        assertThat(report.luck().pValue()).isEqualTo(1);
    }

    @Test
    void theShuffleTestCriesWolfNoMoreOftenThanItSaysItWill() {
        // The claim is that at most 5% of patternless markets get past a 5% bar, even ones with a strong
        // upward drift, where nearly every rule makes money. So make many and count.
        Random random = new Random(2026);
        int markets = 160;
        int fooled = (int) IntStream.range(0, markets).filter(i -> {
            double[] closes = randomPrices(random, 700, i % 2 == 0 ? 0 : 0.001);
            return StrategyLab.run(closes, EnumSet.of(Family.MOMENTUM, Family.BREAKOUT), 0.001, 252).luck().pValue() <= 0.05;
        }).count();

        // 16 of 160 is 2.9 standard errors above 5%: a real fault clears it and bad luck does not.
        assertThat(fooled).isLessThan(16);
    }

    @Test
    void aRealPatternIsFound() {
        // A slow tide under the noise. If the lab called this luck as well, its scepticism would mean nothing.
        Random random = new Random(8);
        double[] closes = new double[1200];
        closes[0] = 100;
        double tide = 0;
        for (int i = 1; i < closes.length; i++) {
            tide = 0.97 * tide + 0.0012 * random.nextGaussian();
            closes[i] = closes[i - 1] * (1 + tide + 0.008 * random.nextGaussian());
        }
        StrategyLab.Report report = StrategyLab.run(closes, ALL, 0.0025, 252);

        assertThat(report.luck().pValue()).isLessThanOrEqualTo(0.01);
        assertThat(report.overfit().probability()).isLessThan(0.5);
    }

    @Test
    void triesOnlyEverRaiseTheBestSoFar() {
        double[] closes = Dice.patternlessMarket(3, 900, 0.012);
        StrategyLab.Luck luck = StrategyLab.run(closes, ALL, 0.0025, 252).luck();

        for (double[] curve : List.of(luck.yours(), luck.shuffled())) {
            for (int i = 1; i < curve.length; i++) {
                assertThat(curve[i]).isGreaterThanOrEqualTo(curve[i - 1]);
            }
        }
        assertThat(luck.shuffled()[luck.shuffled().length - 1]).isGreaterThan(luck.shuffled()[0]);
    }

    @Test
    void aRuleThatIsBestEverywhereIsNotOverfitted() {
        Random random = new Random(4);
        double[][] returns = new double[10][StrategyLab.MIN_DAYS];
        for (int rule = 0; rule < returns.length; rule++) {
            for (int day = 0; day < returns[rule].length; day++) {
                returns[rule][day] = 0.01 * random.nextGaussian() + (rule == 6 ? 0.01 : 0);
            }
        }
        StrategyLab.Overfit overfit = StrategyLab.overfit(returns, 252);

        assertThat(overfit.probability()).isZero();
        assertThat(overfit.lossShare()).isZero();
    }

    @Test
    void tooLittleHistoryIsRefusedRatherThanJudged() {
        double[] closes = randomPrices(new Random(1), 200 + StrategyLab.MIN_DAYS, 0);

        assertThat(StrategyLab.countedDays(closes.length, ALL)).isEqualTo(StrategyLab.MIN_DAYS - 1);
        assertThatThrownBy(() -> StrategyLab.run(closes, ALL, 0, 252)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StrategyLab.run(closes, Set.of(), 0, 252)).isInstanceOf(IllegalArgumentException.class);
    }
}
