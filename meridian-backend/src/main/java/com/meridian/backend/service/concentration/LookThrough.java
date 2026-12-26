package com.meridian.backend.service.concentration;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a portfolio actually owns, once the funds in it are opened up.
 *
 * <p>Counting positions overstates how spread out a portfolio is. A holder of a broad index fund,
 * plus the three shares they liked enough to buy on their own, usually owns those three shares
 * twice: once directly and once inside the fund, which weights by market value and so holds the
 * largest companies most. The position list says four lines. The money says something else. This
 * is written up constantly as the diversification illusion, and it is the reason a portfolio of
 * six funds can still be a single bet.
 *
 * <p>Seeing through a fund needs its constituents, and a constituent list is nearly always
 * partial: the top ten are published, the long tail is not. The temptation is to work with the
 * part that is known and quietly treat the rest as nothing. That is wrong in a specific and
 * dangerous direction — it reports a portfolio as more spread out than it is, which is the
 * comforting error rather than the useful one.
 *
 * <p>So nothing here returns a single number for concentration. Every figure is a bound, and the
 * money that cannot be seen through is carried through the arithmetic by name:
 *
 * <ul>
 *   <li>a company's weight is a <b>floor</b>: what is visible. The unseen part could hold more.
 *   <li>the effective number of holdings is an <b>interval</b>. Its top end is the unseen money
 *       spread infinitely thinly; its bottom end is all of it landing on the largest name already
 *       held. The true figure is inside. The interval narrows as constituents are loaded, and
 *       collapses to a point when a fund is fully known.
 *   <li>overlap between two funds is a <b>floor</b>, for the same reason.
 * </ul>
 *
 * <p>The effective number of holdings is {@code 1 / sum of squared weights} — the reciprocal
 * Herfindahl index. Five equal positions give five; five positions where one is 90% give about
 * 1.2. It answers "how many separate companies does this money behave like", which is the
 * question the position count is mistaken for.
 *
 * <p>Cash is left out of the denominator. Cash is not a concentrated bet on anything, and
 * including it would dilute every weight and flatter the portfolio.
 *
 * <p>Pure: no Spring, no database, no network.
 */
public final class LookThrough {

    private LookThrough() {
    }

    /** A line in the portfolio, valued in one currency. */
    public record Position(String symbol, double value) {
    }

    /** One company inside a fund, as a share of that fund. */
    public record Constituent(String symbol, double weight) {
    }

    /**
     * What is known about the inside of a fund.
     *
     * @param known the constituents on record. Their weights sum to at most 1; whatever is left
     *              over is the part of the fund nobody here can see into.
     */
    public record Fund(String symbol, List<Constituent> known) {

        public double covered() {
            double total = 0;
            for (Constituent c : known) {
                total += c.weight();
            }
            return Math.min(1, Math.max(0, total));
        }
    }

    /** Where a company's money came from. */
    public enum Through {
        /** Held on its own, and not inside any fund on record. */
        DIRECTLY,
        /** Only inside a fund. */
        A_FUND,
        /** Both: bought on its own and held again inside a fund. */
        BOTH
    }

    /**
     * One company's share of the portfolio.
     *
     * @param share  a floor, as a fraction of the invested money. The true share is at least this.
     * @param direct the money held in this company on its own
     * @param inside the money held in it through funds, as far as their constituents are known
     */
    public record Exposure(String symbol, Through through, double share, double direct, double inside) {

        public double value() {
            return direct + inside;
        }
    }

    /** Two funds held at once, and the weight they are known to share. */
    public record Overlap(String one, String other, double atLeastShared) {
    }

    /**
     * How many separate companies the money behaves like.
     *
     * @param atLeast the bottom of the interval: every unseen pound lands on the largest name held
     * @param atMost  the top: the unseen money is spread infinitely thinly
     */
    public record Spread(double atLeast, double atMost) {

        public boolean certain() {
            return Math.abs(atMost - atLeast) < 1e-9;
        }
    }

    /**
     * @param invested     the money in positions, cash excluded
     * @param seenThrough  the fraction of {@code invested} attributed to a named company
     * @param unattributed the rest: money inside funds whose constituents are not on record
     * @param exposures    every company with a floor above zero, largest first
     * @param holdings     the effective number of holdings, as an interval
     * @param overlaps     every pair of funds held together, largest known sharing first
     */
    public record Look(double invested,
                       double seenThrough,
                       double unattributed,
                       List<Exposure> exposures,
                       Spread holdings,
                       List<Overlap> overlaps) {
    }

    /**
     * Opens the funds up and adds everything together.
     *
     * @param positions what is held. A position whose symbol is a key of {@code funds} is opened
     *                  up; anything else counts as itself.
     * @param funds     what is known about the inside of each fund held
     */
    public static Look of(List<Position> positions, Map<String, Fund> funds) {
        double invested = 0;
        for (Position p : positions) {
            invested += Math.max(0, p.value());
        }
        if (invested <= 0) {
            return new Look(0, 0, 0, List.of(), new Spread(0, 0), List.of());
        }

        Map<String, double[]> money = new LinkedHashMap<>();   // symbol -> { direct, inside }
        double unseen = 0;

        for (Position p : positions) {
            double value = Math.max(0, p.value());
            if (value == 0) {
                continue;
            }
            Fund fund = funds.get(p.symbol());
            if (fund == null) {
                money.computeIfAbsent(p.symbol(), s -> new double[2])[0] += value;
                continue;
            }
            for (Constituent c : fund.known()) {
                money.computeIfAbsent(c.symbol(), s -> new double[2])[1] += value * c.weight();
            }
            unseen += value * (1 - fund.covered());
        }

        List<Exposure> exposures = new ArrayList<>();
        for (Map.Entry<String, double[]> e : money.entrySet()) {
            double direct = e.getValue()[0];
            double inside = e.getValue()[1];
            double total = direct + inside;
            if (total <= 0) {
                continue;
            }
            Through through = direct > 0 && inside > 0 ? Through.BOTH : direct > 0 ? Through.DIRECTLY : Through.A_FUND;
            exposures.add(new Exposure(e.getKey(), through, total / invested, direct, inside));
        }
        exposures.sort(Comparator.comparingDouble(Exposure::share).reversed().thenComparing(Exposure::symbol));

        double unattributed = unseen / invested;
        double seenThrough = 0;
        double sumOfSquares = 0;
        double largest = 0;
        for (Exposure e : exposures) {
            seenThrough += e.share();
            sumOfSquares += e.share() * e.share();
            largest = Math.max(largest, e.share());
        }

        // The top of the interval: the unseen money lands on infinitely many new names, each of
        // which contributes nothing of its own to the sum of squares. A supremum, not a value any
        // real portfolio reaches -- which is the point of calling it "at most".
        double atMost = sumOfSquares > 0 ? 1 / sumOfSquares : 1;
        // The bottom: every unseen pound lands on the largest name already held. Nothing worse is
        // arithmetically available, because moving it anywhere else raises a smaller square.
        double worst = sumOfSquares - largest * largest + Math.pow(largest + unattributed, 2);
        double atLeast = worst > 0 ? 1 / worst : 1;
        Spread holdings = new Spread(Math.min(atLeast, atMost), Math.max(atLeast, atMost));

        return new Look(invested, seenThrough, unattributed, exposures, holdings, overlaps(positions, funds));
    }

    /**
     * How much of two funds is the same thing, by weight.
     *
     * <p>The usual figure: for each company, the smaller of the two weights, added up. Two funds
     * tracking the same index score near 1; a US fund and a bond fund score 0. It is a floor,
     * because constituents nobody has loaded cannot be seen to match.
     */
    public static double shared(Fund one, Fund other) {
        Map<String, Double> weights = new LinkedHashMap<>();
        for (Constituent c : one.known()) {
            weights.merge(c.symbol(), c.weight(), Double::sum);
        }
        double total = 0;
        for (Constituent c : other.known()) {
            Double mine = weights.get(c.symbol());
            if (mine != null) {
                total += Math.min(mine, c.weight());
            }
        }
        return total;
    }

    private static List<Overlap> overlaps(List<Position> positions, Map<String, Fund> funds) {
        List<Fund> held = new ArrayList<>();
        for (Position p : positions) {
            Fund fund = funds.get(p.symbol());
            if (fund != null && p.value() > 0 && !held.contains(fund)) {
                held.add(fund);
            }
        }
        List<Overlap> found = new ArrayList<>();
        for (int i = 0; i < held.size(); i++) {
            for (int j = i + 1; j < held.size(); j++) {
                double value = shared(held.get(i), held.get(j));
                if (value > 0) {
                    found.add(new Overlap(held.get(i).symbol(), held.get(j).symbol(), value));
                }
            }
        }
        found.sort(Comparator.comparingDouble(Overlap::atLeastShared).reversed());
        return found;
    }
}
