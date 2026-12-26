package com.meridian.backend.service;

/**
 * What a bad day costs, and whether the portfolio's own history backs that number up.
 *
 * <p>Volatility says how much the value moves on an ordinary day. It says nothing about the shape of the worst days,
 * and real returns have fatter tails than the bell curve: the 2.5% worst days are worse, and arrive in clusters.
 * This class answers two separate questions on plain numbers, so every figure can be checked by hand:
 *
 * <ol>
 *   <li><b>How bad is bad?</b> Value at Risk is the loss the worst 2.5% of days start at. Expected Shortfall is the
 *       average loss once you are in them, which is the figure the Basel market-risk rules moved to, because VaR says
 *       nothing about how far past itself a loss can go. Both are worked out twice: from the days that actually
 *       happened, and from a bell curve fitted to them. The gap between the two is the fat tail, measured.</li>
 *   <li><b>Is the number honest?</b> A forecast is only worth something if it is tested against days it did not see.
 *       {@link #backtest} walks forward one day at a time, forecasts from the window before each day only, and counts
 *       how often the day that followed was worse. Too many breaches and the figure is too small; far too few and it
 *       is too big. Kupiec's test says whether the count is within chance, Christoffersen's says whether the breaches
 *       arrived in clusters, and Acerbi and Szekely's Z2 says whether the losses on breach days were as deep as
 *       Expected Shortfall claimed.</li>
 * </ol>
 *
 * <p>Returns are fractions (0.01 is 1%) and losses are negative, the convention the published formulas use. Every
 * figure this class returns for a loss is a positive number: a VaR of 0.02 means "down 2%". Anything that cannot be
 * worked out from the data given is null, never zero.
 *
 * <p>Sources: Basel Committee, <i>Minimum capital requirements for market risk</i> (MAR33, Expected Shortfall at
 * 97.5%); P. Kupiec, "Techniques for verifying the accuracy of risk measurement models", Journal of Derivatives 3(2),
 * 1995; P. Christoffersen, "Evaluating interval forecasts", International Economic Review 39(4), 1998; C. Acerbi and
 * B. Szekely, "Back-testing expected shortfall", Risk, December 2014 (eq. 6 and eq. 9).
 */
public final class TailRisk {

    /** The tail the Basel market-risk framework measures Expected Shortfall over: the worst 2.5% of days. */
    public static final double BASEL_TAIL = 0.025;
    /** Chi-squared, one degree of freedom, 5%: above this Kupiec's test rejects the breach count. */
    public static final double CHI2_1DOF_5PCT = 3.841458820694124;
    /** Chi-squared, two degrees of freedom, 5%: the threshold for count and clustering together. */
    public static final double CHI2_2DOF_5PCT = 5.991464547107979;
    /**
     * Acerbi and Szekely's published 5% level for Z2 (Risk, December 2014, table D): below this the Expected Shortfall
     * forecast is rejected. They give -0.70 for a normal and for a fat-tailed Student t with many degrees of freedom,
     * and note the level is stable across distributions. A Monte Carlo under the model's own distribution would be
     * exact; this fixed level is what the paper offers for use with Basel's traffic light, and is what is used here.
     */
    public static final double Z2_REJECT_5PCT = -0.70;

    private TailRisk() {
    }

    /**
     * A loss figure and the loss beyond it, both positive fractions.
     *
     * @param valueAtRisk     the loss the worst {@code tail} of days start at
     * @param expectedShortfall the average loss across those days, never smaller than {@code valueAtRisk}
     */
    public record Estimate(double valueAtRisk, double expectedShortfall) {
    }

    /**
     * What walking the history forward found.
     *
     * @param days             days that were forecast and then checked
     * @param breaches         days worse than the forecast
     * @param expectedBreaches how many were expected, {@code days * tail}
     * @param kupiecLr         Kupiec's proportion-of-failures statistic; compare with {@link #CHI2_1DOF_5PCT}
     * @param independenceLr   Christoffersen's clustering statistic; compare with {@link #CHI2_1DOF_5PCT}
     * @param conditionalLr    the two added together; compare with {@link #CHI2_2DOF_5PCT}
     * @param esZ2             Acerbi and Szekely's Z2, or null when nothing breached; compare with
     *                         {@link #Z2_REJECT_5PCT}. Zero is a forecast that was exactly right, negative one that
     *                         was too small, and only a clearly negative value is a failure.
     */
    public record Backtest(int days, int breaches, double expectedBreaches, double kupiecLr, double independenceLr,
                           double conditionalLr, Double esZ2) {

        /** True when the number of breaches is further from expectation than chance explains at 5%. */
        public boolean countRejected() {
            return kupiecLr > CHI2_1DOF_5PCT;
        }

        /** True when breaches arrived in clusters rather than independently, at 5%. */
        public boolean clusteringRejected() {
            return independenceLr > CHI2_1DOF_5PCT;
        }

        /** True when the losses on breach days were deeper than Expected Shortfall claimed, at 5%. */
        public boolean shortfallRejected() {
            return esZ2 != null && esZ2 < Z2_REJECT_5PCT;
        }

        /** True when any of the three tests failed. */
        public boolean anyRejected() {
            return countRejected() || clusteringRejected() || shortfallRejected();
        }
    }

    /**
     * The {@code p} quantile of a sample, by linear interpolation between the two neighbouring days (the usual
     * default, and what numpy.quantile does).
     *
     * @param sorted returns, smallest first; not modified
     */
    public static double quantile(double[] sorted, double p) {
        if (sorted.length == 0) throw new IllegalArgumentException("no returns");
        if (sorted.length == 1) return sorted[0];
        double position = p * (sorted.length - 1);
        int below = (int) Math.floor(position);
        int above = Math.min(below + 1, sorted.length - 1);
        double fraction = position - below;
        return sorted[below] + fraction * (sorted[above] - sorted[below]);
    }

    /**
     * VaR and Expected Shortfall from the days that actually happened. Expected Shortfall is the average of the
     * {@code floor(n * tail)} worst days (Acerbi and Szekely eq. 9), so it needs enough days for that to be at least
     * one: 40 days at the Basel tail.
     *
     * @return null when there are too few days to have a tail at all
     */
    public static Estimate historical(double[] daily, double tail) {
        checkTail(tail);
        if (daily.length < 2) return null;
        int worst = (int) Math.floor(daily.length * tail);
        if (worst < 1) return null;
        double[] sorted = daily.clone();
        java.util.Arrays.sort(sorted);
        double sum = 0;
        for (int i = 0; i < worst; i++) sum += sorted[i];
        return new Estimate(-quantile(sorted, tail), -sum / worst);
    }

    /**
     * VaR and Expected Shortfall if the returns followed a bell curve with the same average and spread. Compared with
     * {@link #historical}, this is how much the bell curve misses the real tail by.
     *
     * @return null with fewer than two days, or when nothing ever moved
     */
    public static Estimate gaussian(double[] daily, double tail) {
        checkTail(tail);
        if (daily.length < 2) return null;
        double mean = 0;
        for (double r : daily) mean += r;
        mean /= daily.length;
        double sumSquares = 0;
        for (double r : daily) sumSquares += (r - mean) * (r - mean);
        double sd = Math.sqrt(sumSquares / (daily.length - 1));
        if (sd <= 0) return null;
        double z = inverseNormalCdf(tail);
        double density = Math.exp(-0.5 * z * z) / Math.sqrt(2 * Math.PI);
        return new Estimate(-(mean + sd * z), -(mean - sd * density / tail));
    }

    /**
     * Turn a one-day figure into a {@code days}-day one by the square root of time. This assumes each day is
     * independent of the last and all days have the same spread, which real markets break in a crisis; it is the
     * convention the Basel rules use for scaling, not a law.
     */
    public static double scaleOverDays(double oneDay, int days) {
        if (days < 1) throw new IllegalArgumentException("days must be at least 1");
        return oneDay * Math.sqrt(days);
    }

    /**
     * Walk the history forward: forecast each day from the {@code window} days before it, then see what that day did.
     * Nothing in a forecast has seen the day it is forecasting.
     *
     * @param window how many past days each forecast is based on
     * @return null when there are not enough days to forecast even one day out of sample, or when the window is too
     *         short to have a tail of its own
     */
    public static Backtest backtest(double[] daily, double tail, int window) {
        checkTail(tail);
        if (window < 2 || Math.floor(window * tail) < 1) return null;
        int days = daily.length - window;
        if (days < 1) return null;

        int[] flags = new int[days];
        int breaches = 0;
        double z2Sum = 0;
        for (int t = 0; t < days; t++) {
            double[] past = java.util.Arrays.copyOfRange(daily, t, t + window);
            Estimate forecast = historical(past, tail);
            if (forecast == null) return null;
            double actual = daily[t + window];
            if (actual + forecast.valueAtRisk() < 0) { // the published exceedance test, losses negative
                flags[t] = 1;
                breaches++;
                z2Sum += actual / (days * tail * forecast.expectedShortfall());
            }
        }
        double kupiec = kupiecLr(days, breaches, tail);
        double independence = independenceLr(flags);
        return new Backtest(days, breaches, days * tail, kupiec, independence, kupiec + independence,
                breaches == 0 ? null : z2Sum + 1);
    }

    /**
     * Kupiec's proportion-of-failures statistic (1995): how surprising this many breaches would be if the forecast
     * were right. Chi-squared with one degree of freedom.
     */
    public static double kupiecLr(int days, int breaches, double tail) {
        checkTail(tail);
        if (days < 1) throw new IllegalArgumentException("no days");
        if (breaches < 0 || breaches > days) throw new IllegalArgumentException("impossible breach count");
        if (breaches == 0) return -2.0 * days * Math.log(1 - tail);
        if (breaches == days) return -2.0 * (days * Math.log(tail));
        double observed = (double) breaches / days;
        return -2.0 * ((days - breaches) * Math.log(1 - tail) + breaches * Math.log(tail)
                - (days - breaches) * Math.log(1 - observed) - breaches * Math.log(observed));
    }

    /**
     * Christoffersen's independence statistic (1998): whether a breach made the next day more likely to breach too.
     * Chi-squared with one degree of freedom. Zero when there is nothing to tell apart.
     *
     * @param flags 1 on a breach day, 0 otherwise, in order
     */
    public static double independenceLr(int[] flags) {
        int n00 = 0;
        int n01 = 0;
        int n10 = 0;
        int n11 = 0;
        for (int i = 1; i < flags.length; i++) {
            if (flags[i - 1] == 0 && flags[i] == 0) n00++;
            else if (flags[i - 1] == 0 && flags[i] == 1) n01++;
            else if (flags[i - 1] == 1 && flags[i] == 0) n10++;
            else n11++;
        }
        int pairs = n00 + n01 + n10 + n11;
        if (pairs == 0 || n01 + n11 == 0) return 0; // no breach to follow: nothing to say about clustering
        double pooled = (double) (n01 + n11) / pairs;
        double afterCalm = n00 + n01 == 0 ? 0 : (double) n01 / (n00 + n01);
        double afterBreach = n10 + n11 == 0 ? 0 : (double) n11 / (n10 + n11);
        double underNull = logLikelihood(pooled, n00 + n10, n01 + n11);
        double underMarkov = logLikelihood(afterCalm, n00, n01) + logLikelihood(afterBreach, n10, n11);
        return -2.0 * (underNull - underMarkov);
    }

    private static double logLikelihood(double p, int zeros, int ones) {
        if (p <= 0 || p >= 1) return 0; // a probability pinned at 0 or 1 contributes nothing to the counts it explains
        return zeros * Math.log(1 - p) + ones * Math.log(p);
    }

    /**
     * The inverse of the standard normal distribution, by Peter Acklam's rational approximation refined with one
     * Halley step, which brings it to about 1e-15 across the range. Used to find the point the worst {@code tail} of
     * a bell curve starts at.
     */
    public static double inverseNormalCdf(double p) {
        if (p <= 0 || p >= 1) throw new IllegalArgumentException("p must be between 0 and 1, exclusive");
        double[] a = {-3.969683028665376e+01, 2.209460984245205e+02, -2.759285104469687e+02,
                1.383577518672690e+02, -3.066479806614716e+01, 2.506628277459239e+00};
        double[] b = {-5.447609879822406e+01, 1.615858368580409e+02, -1.556989798598866e+02,
                6.680131188771972e+01, -1.328068155288572e+01};
        double[] c = {-7.784894002430293e-03, -3.223964580411365e-01, -2.400758277161838e+00,
                -2.549732539343734e+00, 4.374664141464968e+00, 2.938163982698783e+00};
        double[] d = {7.784695709041462e-03, 3.224671290700398e-01, 2.445134137142996e+00, 3.754408661907416e+00};
        double low = 0.02425;
        double x;
        if (p < low) {
            double q = Math.sqrt(-2 * Math.log(p));
            x = (((((c[0] * q + c[1]) * q + c[2]) * q + c[3]) * q + c[4]) * q + c[5])
                    / ((((d[0] * q + d[1]) * q + d[2]) * q + d[3]) * q + 1);
        } else if (p <= 1 - low) {
            double q = p - 0.5;
            double r = q * q;
            x = (((((a[0] * r + a[1]) * r + a[2]) * r + a[3]) * r + a[4]) * r + a[5]) * q
                    / (((((b[0] * r + b[1]) * r + b[2]) * r + b[3]) * r + b[4]) * r + 1);
        } else {
            double q = Math.sqrt(-2 * Math.log(1 - p));
            x = -(((((c[0] * q + c[1]) * q + c[2]) * q + c[3]) * q + c[4]) * q + c[5])
                    / ((((d[0] * q + d[1]) * q + d[2]) * q + d[3]) * q + 1);
        }
        double error = normalCdf(x) - p;
        double density = Math.exp(-0.5 * x * x) / Math.sqrt(2 * Math.PI);
        double u = error / density;
        return x - u / (1 + x * u / 2);
    }

    /** The standard normal distribution function, from the complementary error function. */
    public static double normalCdf(double x) {
        return 0.5 * erfc(-x / Math.sqrt(2));
    }

    /**
     * The complementary error function, by W. J. Cody's rational Chebyshev approximation as used in Numerical
     * Recipes' {@code erfc}, accurate to about 1e-16 relative.
     */
    private static double erfc(double x) {
        double z = Math.abs(x);
        double t = 2.0 / (2.0 + z);
        double ty = 4.0 * t - 2.0;
        double[] cof = {-1.3026537197817094, 6.4196979235649026e-1, 1.9476473204185836e-2, -9.561514786808631e-3,
                -9.46595344482036e-4, 3.66839497852761e-4, 4.2523324806907e-5, -2.0278578112534e-5,
                -1.624290004647e-6, 1.303655835580e-6, 1.5626441722e-8, -8.5238095915e-8,
                6.529054439e-9, 5.059343495e-9, -9.91364156e-10, -2.27365122e-10,
                9.6467911e-11, 2.394038e-12, -6.886027e-12, 8.94487e-13,
                3.13092e-13, -1.12708e-13, 3.81e-16, 7.106e-15};
        double d = 0;
        double dd = 0;
        for (int j = cof.length - 1; j > 0; j--) {
            double tmp = d;
            d = ty * d - dd + cof[j];
            dd = tmp;
        }
        double answer = t * Math.exp(-z * z + 0.5 * (cof[0] + ty * d) - dd);
        return x >= 0 ? answer : 2.0 - answer;
    }

    private static void checkTail(double tail) {
        if (tail <= 0 || tail >= 0.5) throw new IllegalArgumentException("tail must be between 0 and 0.5, exclusive");
    }
}
