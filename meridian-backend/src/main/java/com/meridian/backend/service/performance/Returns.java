package com.meridian.backend.service.performance;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * What the money actually earned, as opposed to how the investments did.
 *
 * <p>These are two different questions and most places answer only one of them. A fund or an index
 * reports a <em>time-weighted</em> return, which strips out the effect of money arriving and
 * leaving: it has to, because a fund manager cannot be judged on when their clients deposit.
 * Meridian already reports that one next to a benchmark. But a person with a portfolio is not a
 * fund manager. Their deposits are their own decisions, and the number they want is what their own
 * money earned, which is the <em>money-weighted</em> return — the rate at which the capital
 * actually compounded, with every contribution counted on the day it was made.
 *
 * <p><strong>The gap between the two is not a measure of bad timing,</strong> and this class will
 * not present it as one. That inference is the commonest error in the whole subject. Somebody who
 * pays in the same amount every month, and makes no decisions at all, will still show a
 * money-weighted return that differs from the time-weighted one, purely because of when the money
 * happened to arrive relative to what the market then did. Reading that difference as a verdict on
 * the investor is what has made the widely quoted "behaviour gap" figures disputed: the criticism
 * of them is precisely that dollar-cost averaging gets scored as mistiming.
 *
 * <p>The comparison that does mean something is in {@link #matched}: the same cash flows, on the
 * same days, put into the benchmark instead. That holds the timing of contributions identical, so
 * what is left over really is down to what was bought and when it was traded.
 *
 * <p>Pure: no Spring, no database, no network.
 */
public final class Returns {

    private Returns() {
    }

    /** XIRR's day count, and the one every spreadsheet uses. */
    private static final double DAYS_IN_YEAR = 365.0;

    /** The search is bounded. Outside this a rate is reported as unavailable rather than guessed. */
    private static final double LOWEST_RATE = -0.999_999;
    private static final double HIGHEST_RATE = 100.0;
    private static final int BISECTIONS = 200;

    /**
     * Money crossing the portfolio's boundary.
     *
     * @param on     the day it happened
     * @param amount positive for money paid in, negative for money taken out. This is the
     *               investor's-eye view, not the accountant's: paying in is a positive thing you did.
     */
    public record Flow(LocalDate on, double amount) {
    }

    /**
     * An annualised money-weighted return, or {@code NaN} when there isn't one.
     *
     * @param rate      the annualised rate, as a fraction: 0.07 is 7% a year
     * @param unique    false when the cash flows change sign more than once, so more than one rate
     *                  could solve the equation and this is only the one that was found first
     * @param paidIn    total money paid in over the window
     * @param takenOut  total money taken out
     * @param endValue  what the portfolio was worth at the end
     */
    public record MoneyWeighted(double rate, boolean unique, double paidIn, double takenOut, double endValue) {

        public boolean available() {
            return !Double.isNaN(rate);
        }

        /** Money made: what came out plus what is left, less what went in. Always defined. */
        public double profit() {
            return takenOut + endValue - paidIn;
        }
    }

    /**
     * The annualised rate at which the money actually compounded (XIRR).
     *
     * <p>Solves for the rate that makes the present value of every contribution equal the present
     * value of everything taken out plus what is left at the end. Found by bisection on a bracket
     * rather than by Newton's method: Newton is faster and can run away on these equations, and a
     * wrong answer here is worse than a slow one.
     *
     * @param flows    money in and out, in any order; a flow after {@code endOn} is ignored
     * @param endValue what the portfolio was worth on {@code endOn}
     * @return the rate, with {@code NaN} when the equation has no solution in the searched range —
     *         which happens for a portfolio with nothing paid in, or one that was wiped out
     */
    public static MoneyWeighted moneyWeighted(List<Flow> flows, double endValue, LocalDate endOn) {
        List<Flow> within = flows.stream()
                .filter(flow -> !flow.on().isAfter(endOn))
                .sorted(Comparator.comparing(Flow::on))
                .toList();
        double paidIn = within.stream().mapToDouble(Flow::amount).filter(amount -> amount > 0).sum();
        double takenOut = -within.stream().mapToDouble(Flow::amount).filter(amount -> amount < 0).sum();

        if (within.isEmpty()) {
            return new MoneyWeighted(Double.NaN, true, 0, 0, endValue);
        }
        LocalDate start = within.getFirst().on();
        if (start.equals(endOn)) {
            // Everything happened on one day. There is no length of time for a rate to apply over.
            return new MoneyWeighted(Double.NaN, true, paidIn, takenOut, endValue);
        }

        // The investor pays in (positive) and receives back (negative, plus the end value). For the
        // equation, flip to the cash-flow convention: what you hand over is negative.
        List<double[]> terms = new ArrayList<>(within.size() + 1);
        for (Flow flow : within) {
            terms.add(new double[]{-flow.amount(), ChronoUnit.DAYS.between(start, flow.on())});
        }
        terms.add(new double[]{endValue, ChronoUnit.DAYS.between(start, endOn)});

        boolean unique = signChanges(terms) <= 1;
        double rate = solve(terms);
        return new MoneyWeighted(rate, unique, paidIn, takenOut, endValue);
    }

    /** How many times the cash flows change sign. One change means exactly one positive root. */
    private static int signChanges(List<double[]> terms) {
        int changes = 0;
        double previous = 0;
        for (double[] term : terms) {
            if (term[0] == 0) {
                continue;
            }
            if (previous != 0 && Math.signum(term[0]) != Math.signum(previous)) {
                changes++;
            }
            previous = term[0];
        }
        return changes;
    }

    private static double presentValue(List<double[]> terms, double rate) {
        double total = 0;
        for (double[] term : terms) {
            total += term[0] / Math.pow(1 + rate, term[1] / DAYS_IN_YEAR);
        }
        return total;
    }

    /** Bisection on a bracketed sign change. Returns NaN when the range holds no root. */
    private static double solve(List<double[]> terms) {
        double low = LOWEST_RATE;
        double high = HIGHEST_RATE;
        double atLow = presentValue(terms, low);
        double atHigh = presentValue(terms, high);
        if (!Double.isFinite(atLow) || !Double.isFinite(atHigh) || Math.signum(atLow) == Math.signum(atHigh)) {
            return Double.NaN;
        }
        for (int i = 0; i < BISECTIONS; i++) {
            double middle = (low + high) / 2;
            double atMiddle = presentValue(terms, middle);
            if (atMiddle == 0) {
                return middle;
            }
            if (Math.signum(atMiddle) == Math.signum(atLow)) {
                low = middle;
                atLow = atMiddle;
            } else {
                high = middle;
            }
        }
        return (low + high) / 2;
    }

    /**
     * The benchmark's closing price on a day, or the last one before it.
     *
     * <p>A function rather than a map because a flow can land on a weekend or a holiday, when the
     * index did not trade and the money would in practice have gone in at the next open.
     */
    @FunctionalInterface
    public interface Prices {
        /** The price to buy at on or before this day, or {@code NaN} if the record does not reach back that far. */
        double on(LocalDate day);
    }

    /**
     * What the same cash flows would have come to in the benchmark.
     *
     * @param units    units of the benchmark held at the end
     * @param endValue what those units were worth
     * @param rate     the money-weighted return of that counterfactual, directly comparable to the
     *                 investor's own, because the flows and their dates are identical
     * @param missed   flows that could not be invested because the price record does not reach them
     */
    public record Matched(double units, double endValue, MoneyWeighted rate, int missed) {
    }

    /**
     * The same money, on the same days, put into the benchmark instead.
     *
     * <p>This is the comparison worth making. Both sides see the same deposits on the same dates, so
     * the timing of contributions — which is not a skill and not a mistake — cancels out, and the
     * difference that remains is what was bought and when it was traded.
     *
     * <p>A withdrawal sells units at that day's price. If more is withdrawn than the counterfactual
     * holds, it sells down to nothing rather than going short: the investor took out money their own
     * portfolio had, and a benchmark that went on owing units would not be a thing anybody could
     * have done.
     */
    public static Matched matched(List<Flow> flows, Prices prices, LocalDate endOn) {
        List<Flow> within = flows.stream()
                .filter(flow -> !flow.on().isAfter(endOn))
                .sorted(Comparator.comparing(Flow::on))
                .toList();
        double units = 0;
        int missed = 0;
        List<Flow> actioned = new ArrayList<>(within.size());
        for (Flow flow : within) {
            double price = prices.on(flow.on());
            if (!Double.isFinite(price) || price <= 0) {
                missed++;
                continue;
            }
            double wanted = flow.amount() / price;
            if (wanted < 0 && -wanted > units) {
                // Sell down to nothing rather than short the index.
                actioned.add(new Flow(flow.on(), -units * price));
                units = 0;
            } else {
                actioned.add(flow);
                units += wanted;
            }
        }
        double finalPrice = prices.on(endOn);
        double endValue = Double.isFinite(finalPrice) ? units * finalPrice : Double.NaN;
        return new Matched(units, endValue, moneyWeighted(actioned, endValue, endOn), missed);
    }

    /**
     * The linear approximation the industry calls Modified Dietz, kept for one reason: several
     * brokerages report it, sometimes labelled as a time-weighted return, and somebody comparing
     * Meridian's figure with their broker's should be able to see where the difference comes from.
     *
     * <p>It weights each flow by the fraction of the period it was present for, which is the same
     * thing as assuming the return was earned evenly across the window.
     *
     * @return the return over the whole window, not annualised, or {@code NaN} if nothing was invested
     */
    public static double modifiedDietz(double startValue, double endValue, List<Flow> flows,
                                       LocalDate startOn, LocalDate endOn) {
        double length = ChronoUnit.DAYS.between(startOn, endOn);
        if (length <= 0) {
            return Double.NaN;
        }
        double net = 0;
        double weighted = 0;
        for (Flow flow : flows) {
            if (flow.on().isBefore(startOn) || flow.on().isAfter(endOn)) {
                continue;
            }
            double held = (length - ChronoUnit.DAYS.between(startOn, flow.on())) / length;
            net += flow.amount();
            weighted += flow.amount() * held;
        }
        double average = startValue + weighted;
        if (average == 0) {
            return Double.NaN;
        }
        return (endValue - startValue - net) / average;
    }
}
