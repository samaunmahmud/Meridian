package com.meridian.backend.service.stops;

import java.util.Arrays;
import java.util.List;

/**
 * Whether a stop is far enough away to survive the instrument's own ordinary movement.
 *
 * <p>A stop placed inside the range a share routinely covers in a day is not protection; it is a
 * near-certain exit at a time nothing has gone wrong. The trade closes, the price carries on where
 * it was going, and the loss is attributed to bad luck rather than to arithmetic. Trading
 * education says this constantly, usually as a rule of thumb about multiples of the Average True
 * Range. The rule of thumb is widely asserted and not something this class treats as established.
 *
 * <p>What it does instead is give two answers to one question — how likely is this stop to be
 * touched by ordinary movement before the position is closed — and show them side by side, because
 * where they disagree is the interesting part.
 *
 * <p><b>From a model.</b> Treating the log price as a random walk with no trend, the chance of ever
 * touching a barrier within a window has a closed form, by the reflection principle. It is exact
 * for that model, and the model is wrong in a known direction: real returns have fatter tails than
 * a normal, so this figure is a floor rather than an estimate.
 *
 * <p><b>From the instrument's own history.</b> How often a fall of this size actually happened,
 * counted over every window of that length in the record. This assumes nothing about the shape of
 * anything. It is the figure to believe when the two disagree, and the disagreement is itself
 * worth reading: a model number far below the historical one says the tails are doing the work.
 *
 * <p>Pure: no Spring, no database, no network.
 */
public final class StopDistance {

    private StopDistance() {
    }

    /** Fewer bars than this and neither figure is worth printing. */
    public static final int MIN_BARS = 60;

    /** The window the practitioners' measure is quoted over. */
    public static final int ATR_DAYS = 14;

    /** One day's bar. */
    public record Bar(double high, double low, double close) {
    }

    /**
     * @param dailySigma     the standard deviation of daily log returns
     * @param annualSigma    the same, annualised over 252 trading days
     * @param atr            the Average True Range over {@value #ATR_DAYS} days
     * @param atrFraction    that range as a fraction of the latest close
     * @param bars           how many bars it was measured from
     */
    public record Movement(double dailySigma, double annualSigma, double atr, double atrFraction, int bars) {

        public boolean enough() {
            return bars >= MIN_BARS;
        }
    }

    /**
     * @param stopFraction     how far below the price the stop sits, as a fraction
     * @param atrMultiple      that distance in units of the Average True Range
     * @param modelChance      the chance of touching it under a driftless random walk
     * @param historicalChance how often a fall that size actually happened, or NaN without enough record
     * @param windows          how many windows of the record the historical figure counts
     * @param touched          how many of them fell that far
     * @param days             the window both figures are over
     * @param verdict          what it comes to, in plain words
     */
    public record Verdict(double stopFraction, double atrMultiple, double modelChance, double historicalChance,
                          int windows, int touched, int days, String verdict) {

        /** True when ordinary movement is more likely than not to close this position. */
        public boolean insideTheNoise() {
            double chance = Double.isNaN(historicalChance) ? modelChance : historicalChance;
            return chance >= 0.5;
        }

        /** The model being well below history is the tails doing the work, and worth saying. */
        public boolean tailsMatter() {
            return !Double.isNaN(historicalChance) && historicalChance - modelChance >= 0.10;
        }
    }

    /** How much this instrument moves, measured from its own bars. */
    public static Movement movement(List<Bar> bars) {
        if (bars.size() < 2) {
            return new Movement(Double.NaN, Double.NaN, Double.NaN, Double.NaN, bars.size());
        }
        double[] returns = new double[bars.size() - 1];
        for (int i = 1; i < bars.size(); i++) {
            double before = bars.get(i - 1).close();
            double now = bars.get(i).close();
            returns[i - 1] = before > 0 && now > 0 ? Math.log(now / before) : 0;
        }
        double sigma = standardDeviation(returns);
        double atr = averageTrueRange(bars, ATR_DAYS);
        double last = bars.get(bars.size() - 1).close();
        return new Movement(sigma, sigma * Math.sqrt(252), atr, last > 0 ? atr / last : Double.NaN, bars.size());
    }

    /**
     * Wilder's True Range averaged over the last {@code days} bars: the greatest of today's range,
     * the gap up from yesterday's close and the gap down from it. The gaps are the point — a share
     * that opens five per cent below yesterday has moved five per cent, whatever its own bar says.
     *
     * <p>A simple mean rather than Wilder's smoothing, because a plain average of the last fourteen
     * days is what a reader can check by hand, and the difference between the two is far smaller
     * than the thing being decided.
     */
    public static double averageTrueRange(List<Bar> bars, int days) {
        if (bars.size() < 2) {
            return Double.NaN;
        }
        int from = Math.max(1, bars.size() - days);
        double total = 0;
        int counted = 0;
        for (int i = from; i < bars.size(); i++) {
            Bar bar = bars.get(i);
            double previousClose = bars.get(i - 1).close();
            double range = Math.max(bar.high() - bar.low(),
                    Math.max(Math.abs(bar.high() - previousClose), Math.abs(bar.low() - previousClose)));
            total += range;
            counted++;
        }
        return counted == 0 ? Double.NaN : total / counted;
    }

    /**
     * The chance that a driftless random walk ever touches a barrier a given distance below, within
     * a window, by the reflection principle: {@code P = 2 * Phi(-d / (sigma * sqrt(T)))}.
     *
     * <p>Exact for that model. "Ever touches" rather than "ends below", which is the distinction
     * that matters for a stop and the one a naive calculation gets wrong: a stop does not care
     * where the price finishes, only whether it was ever reached. The two differ by a factor of
     * two, so getting it wrong halves every figure.
     *
     * <p>No drift is assumed on purpose. A stop is being judged on whether ordinary movement
     * reaches it, and putting an expected return into that would be deciding the question with an
     * assumption nobody can defend over twenty days.
     *
     * @param dropFraction how far below the price the barrier sits, as a positive fraction
     * @param dailySigma   the standard deviation of daily log returns
     * @param days         the window
     */
    public static double touchChance(double dropFraction, double dailySigma, int days) {
        if (dropFraction <= 0) {
            return 1;
        }
        if (dailySigma <= 0 || days <= 0 || Double.isNaN(dailySigma)) {
            return Double.NaN;
        }
        // The barrier in log terms: a 10% fall is log(0.9), which is -0.105, not -0.10.
        double barrier = -Math.log(1 - Math.min(dropFraction, 0.999999));
        double spread = dailySigma * Math.sqrt(days);
        return Math.min(1, 2 * normalCdf(-barrier / spread));
    }

    /**
     * How often a fall of this size actually happened, over every window of that length in the
     * record.
     *
     * <p>The low of each day is used, not its close: a stop is touched intraday, and counting
     * closes only would miss every day that dipped and recovered — which is precisely the day a
     * stop that is too tight gets taken out on.
     *
     * @return how many windows fell that far, and how many windows there were
     */
    public static int[] historicalTouches(List<Bar> bars, double dropFraction, int days) {
        if (bars.size() < days + 1 || dropFraction <= 0) {
            return new int[]{0, 0};
        }
        int touched = 0;
        int windows = 0;
        for (int start = 0; start + days < bars.size(); start++) {
            double from = bars.get(start).close();
            if (from <= 0) {
                continue;
            }
            double floor = from * (1 - dropFraction);
            boolean hit = false;
            for (int i = start + 1; i <= start + days && !hit; i++) {
                if (bars.get(i).low() <= floor) {
                    hit = true;
                }
            }
            windows++;
            if (hit) {
                touched++;
            }
        }
        return new int[]{touched, windows};
    }

    /**
     * Both answers for one stop, with the words to go with them.
     *
     * @param price        what the share is worth now
     * @param stopPrice    where the stop sits
     * @param bars         the instrument's own history, oldest first
     * @param days         how long the position is expected to be held
     */
    public static Verdict judge(double price, double stopPrice, List<Bar> bars, int days) {
        double dropFraction = price <= 0 ? Double.NaN : (price - stopPrice) / price;
        Movement movement = movement(bars);
        double modelChance = touchChance(dropFraction, movement.dailySigma(), days);
        int[] history = historicalTouches(bars, dropFraction, days);
        double historicalChance = history[1] == 0 ? Double.NaN : (double) history[0] / history[1];
        double atrMultiple = Double.isNaN(movement.atr()) || movement.atr() <= 0
                ? Double.NaN
                : (price - stopPrice) / movement.atr();

        return new Verdict(dropFraction, atrMultiple, modelChance, historicalChance,
                history[1], history[0], days, words(dropFraction, atrMultiple, modelChance, historicalChance, days));
    }

    private static String words(double dropFraction, double atrMultiple, double modelChance,
                                double historicalChance, int days) {
        if (Double.isNaN(dropFraction) || dropFraction <= 0) {
            return "The stop is at or above the price, so it would fire straight away.";
        }
        double believed = Double.isNaN(historicalChance) ? modelChance : historicalChance;
        if (Double.isNaN(believed)) {
            return "There is not enough price history to say how likely this stop is to be touched.";
        }
        String room = Double.isNaN(atrMultiple) ? ""
                : " The stop is " + round(atrMultiple) + " times this share's average daily range away.";
        String chance = "On this share's own record, a fall that far happened in "
                + Math.round(believed * 100) + " of every 100 stretches of " + days
                + (days == 1 ? " day." : " days.");
        if (believed >= 0.5) {
            return chance + " That is more often than not, so this stop is inside the share's ordinary "
                    + "movement: it is likelier to close the position on an average week than on a bad one."
                    + room;
        }
        if (believed >= 0.2) {
            return chance + " It will be touched by ordinary movement often enough to plan for." + room;
        }
        return chance + " That is outside the share's ordinary movement." + room;
    }

    // ---- small maths ----

    static double standardDeviation(double[] values) {
        if (values.length < 2) {
            return Double.NaN;
        }
        double mean = Arrays.stream(values).sum() / values.length;
        double sum = 0;
        for (double value : values) {
            sum += (value - mean) * (value - mean);
        }
        // Sample standard deviation: the mean was estimated from the same data.
        return Math.sqrt(sum / (values.length - 1));
    }

    /** Abramowitz and Stegun 7.1.26, good to about 1.5e-7 absolute. */
    static double normalCdf(double z) {
        return 0.5 * (1 + erf(z / Math.sqrt(2)));
    }

    static double erf(double x) {
        double sign = Math.signum(x);
        double a = Math.abs(x);
        double t = 1 / (1 + 0.3275911 * a);
        double y = 1 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t
                + 0.254829592) * t * Math.exp(-a * a);
        return sign * y;
    }

    private static double round(double value) {
        return Math.round(value * 10) / 10.0;
    }
}
