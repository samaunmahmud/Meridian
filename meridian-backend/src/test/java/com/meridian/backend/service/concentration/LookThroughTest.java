package com.meridian.backend.service.concentration;

import com.meridian.backend.service.concentration.LookThrough.Constituent;
import com.meridian.backend.service.concentration.LookThrough.Fund;
import com.meridian.backend.service.concentration.LookThrough.Look;
import com.meridian.backend.service.concentration.LookThrough.Position;
import com.meridian.backend.service.concentration.LookThrough.Through;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class LookThroughTest {

    private static final Fund SPY = new Fund("SPY", List.of(
            new Constituent("NVDA", 0.075), new Constituent("AAPL", 0.068),
            new Constituent("MSFT", 0.062), new Constituent("AMZN", 0.040),
            new Constituent("JPM", 0.015)));

    @Test
    void aShareBoughtOnItsOwnAndHeldAgainInsideAFundIsCountedOnce() {
        Look look = LookThrough.of(
                List.of(new Position("SPY", 1000), new Position("NVDA", 1000)),
                Map.of("SPY", SPY));

        LookThrough.Exposure nvda = look.exposures().get(0);
        assertThat(nvda.symbol()).isEqualTo("NVDA");
        assertThat(nvda.through()).isEqualTo(Through.BOTH);
        assertThat(nvda.direct()).isEqualTo(1000.0);
        assertThat(nvda.inside()).isCloseTo(75.0, within(1e-9));
        // Not 50% as the position list suggests, and not 55% from double counting the fund's slice.
        assertThat(nvda.share()).isCloseTo(0.5375, within(1e-9));
    }

    @Test
    void aFundWithNothingOnRecordIsNotReadAsOneLargeCompany() {
        Look look = LookThrough.of(
                List.of(new Position("SPY", 9000), new Position("NVDA", 1000)),
                Map.of("SPY", new Fund("SPY", List.of())));

        // The failure this guards against: calling the whole 90% a position in a company named SPY
        // and announcing a broad index fund as the most concentrated bet in the portfolio.
        assertThat(look.exposures()).extracting(LookThrough.Exposure::symbol).containsExactly("NVDA");
        assertThat(look.unattributed()).isCloseTo(0.9, within(1e-12));
        assertThat(look.holdings().atLeast()).isCloseTo(1.0, within(1e-12));
        assertThat(look.holdings().atMost()).isCloseTo(100.0, within(1e-9));
        assertThat(look.holdings().certain()).isFalse();
    }

    @Test
    void aFullyKnownFundLeavesNoIntervalAtAll() {
        Fund whole = new Fund("FUN", List.of(
                new Constituent("AAA", 0.5), new Constituent("BBB", 0.3), new Constituent("CCC", 0.2)));

        Look look = LookThrough.of(List.of(new Position("FUN", 1000)), Map.of("FUN", whole));

        assertThat(look.unattributed()).isCloseTo(0, within(1e-12));
        assertThat(look.holdings().certain()).isTrue();
        assertThat(look.holdings().atLeast()).isCloseTo(1 / 0.38, within(1e-12));
    }

    @Test
    void cashIsNotCountedBecauseCashIsNotABetOnAnything() {
        // Cash never reaches here: it is not a position. The denominator is the invested money, so
        // a portfolio half in cash still reports what the invested half is concentrated in.
        Look look = LookThrough.of(List.of(new Position("AAA", 500), new Position("BBB", 500)), Map.of());

        assertThat(look.invested()).isEqualTo(1000.0);
        assertThat(look.exposures().get(0).share()).isCloseTo(0.5, within(1e-12));
    }

    @Test
    void nothingHeldIsNotADivisionByZero() {
        Look look = LookThrough.of(List.of(), Map.of());

        assertThat(look.invested()).isZero();
        assertThat(look.exposures()).isEmpty();
        assertThat(look.holdings().atMost()).isZero();
    }

    @Test
    void overlapIsTheSmallerOfTheTwoWeightsAddedUp() {
        Fund qqq = new Fund("QQQ", List.of(
                new Constituent("NVDA", 0.09), new Constituent("AAPL", 0.085),
                new Constituent("MSFT", 0.08), new Constituent("TSLA", 0.03)));

        // 0.075 + 0.068 + 0.062. TSLA is in neither both, AMZN and JPM are not in QQQ.
        assertThat(LookThrough.shared(SPY, qqq)).isCloseTo(0.205, within(1e-12));
        assertThat(LookThrough.shared(SPY, SPY)).isCloseTo(SPY.covered(), within(1e-12));
    }

    @Test
    void twoFundsHeldTogetherAreReportedAsAPair() {
        Fund qqq = new Fund("QQQ", List.of(new Constituent("NVDA", 0.09)));

        Look look = LookThrough.of(
                List.of(new Position("SPY", 500), new Position("QQQ", 500)),
                Map.of("SPY", SPY, "QQQ", qqq));

        assertThat(look.overlaps()).hasSize(1);
        assertThat(look.overlaps().get(0).atLeastShared()).isCloseTo(0.075, within(1e-12));
    }

    /**
     * The interval is the whole claim of this class, so it is tested the way a claim is tested:
     * by trying to break it.
     *
     * <p>Every run invents a portfolio with some of its money invisible, then realises that
     * invisible money many different ways — spread over new companies, piled onto ones already
     * held, or both — and checks the effective number of holdings never escapes the bounds that
     * were quoted before any of it was known. A bound that is only ever checked against the case
     * that inspired it is not a bound.
     */
    @Test
    void theEffectiveHoldingsIntervalContainsEveryWayTheUnseenMoneyCouldFall() {
        Random random = new Random(20261225L);

        for (int trial = 0; trial < 2000; trial++) {
            int visible = 1 + random.nextInt(5);
            double unseen = random.nextBoolean() ? 0 : random.nextDouble() * 0.9;

            List<Position> positions = new ArrayList<>();
            double total = 0;
            for (int i = 0; i < visible; i++) {
                double value = 1 + random.nextDouble() * 99;
                positions.add(new Position("C" + i, value));
                total += value;
            }
            // One fund holding nothing but the unseen share, so the maths has something to hide.
            double hidden = total * unseen / Math.max(1e-9, 1 - unseen);
            positions.add(new Position("FUND", hidden));
            Look quoted = LookThrough.of(positions, Map.of("FUND", new Fund("FUND", List.of())));

            for (int attempt = 0; attempt < 25; attempt++) {
                List<Constituent> inside = new ArrayList<>();
                int pieces = 1 + random.nextInt(40);
                double[] cut = new double[pieces];
                double sum = 0;
                for (int i = 0; i < pieces; i++) {
                    cut[i] = random.nextDouble();
                    sum += cut[i];
                }
                for (int i = 0; i < pieces; i++) {
                    // Half the time the hidden money turns out to be a company already held.
                    String symbol = random.nextBoolean() ? "C" + random.nextInt(visible) : "H" + i;
                    inside.add(new Constituent(symbol, cut[i] / sum));
                }
                Look revealed = LookThrough.of(positions, Map.of("FUND", new Fund("FUND", inside)));

                assertThat(revealed.holdings().certain()).isTrue();
                assertThat(revealed.holdings().atLeast())
                        .as("trial %d attempt %d", trial, attempt)
                        .isBetween(quoted.holdings().atLeast() - 1e-9, quoted.holdings().atMost() + 1e-9);
            }
        }
    }
}
