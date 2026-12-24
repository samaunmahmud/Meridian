package com.meridian.backend.service.behaviour;

import java.util.Arrays;

/**
 * The two significance tests the behaviour report needs, and nothing else.
 *
 * <p>They are here because a behaviour report without them is a horoscope. Told that he sells
 * winners 1.6 times as readily as losers, a trader will believe it; if that came from nine trades
 * it means nothing, and a number presented without saying so is worse than no number. So every
 * claim the report makes carries a test, and the report says plainly when a difference could just
 * as easily be chance.
 *
 * <p>Both are checked against SciPy in the tests. Pure arithmetic: no Spring, no database.
 */
public final class Stats {

    private Stats() {
    }

    /** A difference and how surprised we should be by it. */
    public record Test(double statistic, double pValue, boolean significant) {

        /** The conventional line. Nothing magic about it, which the report says out loud. */
        public static final double ALPHA = 0.05;
    }

    /**
     * Two-sided two-proportion z-test, pooled.
     *
     * <p>Used on the two rates behind the disposition ratio: the share of gains realised against
     * the share of losses realised. The ratio of the two is the headline, but the ratio alone
     * cannot say whether the gap is real, and a ratio built on four gains and three losses will
     * happily read 1.8.
     */
    public static Test twoProportions(int successesA, int totalA, int successesB, int totalB) {
        if (totalA <= 0 || totalB <= 0) {
            return new Test(0, 1, false);
        }
        double pA = successesA / (double) totalA;
        double pB = successesB / (double) totalB;
        double pooled = (successesA + successesB) / (double) (totalA + totalB);
        double standardError = Math.sqrt(pooled * (1 - pooled) * (1.0 / totalA + 1.0 / totalB));
        if (standardError == 0) {
            // Every observation went the same way in both groups: there is no difference to test.
            return new Test(0, 1, false);
        }
        double z = (pA - pB) / standardError;
        double p = 2 * (1 - normalCdf(Math.abs(z)));
        return new Test(z, p, p < Test.ALPHA);
    }

    /**
     * Two-sided Mann-Whitney U test with a normal approximation and a tie correction.
     *
     * <p>Used on holding times, which are the other half of the disposition effect and are badly
     * skewed: a few positions held for months sit alongside many held for hours. A t-test on that
     * is a test of the outliers. Mann-Whitney asks only whether one sample tends to sit above the
     * other, which is the actual question.
     *
     * <p>The normal approximation with SciPy's defaults: the same tie correction, and the same
     * half-unit continuity correction, so the two agree. The correction matters more than it
     * looks — leaving it out moved a p-value from 0.027 to 0.020 on a small sample here, which is
     * the difference between reporting a finding and not.
     */
    public static Test mannWhitney(double[] a, double[] b) {
        if (a.length == 0 || b.length == 0) {
            return new Test(0, 1, false);
        }
        int n = a.length;
        int m = b.length;
        double[] all = new double[n + m];
        System.arraycopy(a, 0, all, 0, n);
        System.arraycopy(b, 0, all, n, m);
        double[] ranks = rank(all);
        double rankSumA = 0;
        for (int i = 0; i < n; i++) {
            rankSumA += ranks[i];
        }
        double u = rankSumA - n * (n + 1) / 2.0;
        double mean = n * (double) m / 2;
        double tieTerm = tieCorrection(all);
        double size = n + m;
        double variance = n * (double) m / 12.0 * ((size + 1) - tieTerm / (size * (size - 1)));
        if (variance <= 0) {
            return new Test(u, 1, false);
        }
        // Continuity correction: the discrete U is being read off a continuous normal, so half a
        // unit is taken off the distance from the mean before the tail is measured.
        double distance = Math.max(0, Math.abs(u - mean) - 0.5);
        double z = distance / Math.sqrt(variance);
        double p = Math.min(1, 2 * (1 - normalCdf(z)));
        return new Test(u, p, p < Test.ALPHA);
    }

    /** Average ranks, ties sharing their mean rank as both SciPy and the textbook require. */
    private static double[] rank(double[] values) {
        int size = values.length;
        Integer[] order = new Integer[size];
        for (int i = 0; i < size; i++) {
            order[i] = i;
        }
        Arrays.sort(order, (x, y) -> Double.compare(values[x], values[y]));
        double[] ranks = new double[size];
        int i = 0;
        while (i < size) {
            int j = i;
            while (j + 1 < size && values[order[j + 1]] == values[order[i]]) {
                j++;
            }
            double shared = (i + j) / 2.0 + 1;
            for (int k = i; k <= j; k++) {
                ranks[order[k]] = shared;
            }
            i = j + 1;
        }
        return ranks;
    }

    /** Sum of t^3 - t over the tied groups, which is what shrinks the variance. */
    private static double tieCorrection(double[] values) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        double total = 0;
        int i = 0;
        while (i < sorted.length) {
            int j = i;
            while (j + 1 < sorted.length && sorted[j + 1] == sorted[i]) {
                j++;
            }
            double tied = j - i + 1;
            total += tied * tied * tied - tied;
            i = j + 1;
        }
        return total;
    }

    /**
     * The standard normal CDF, through the error function.
     *
     * <p>Abramowitz and Stegun 7.1.26. Its absolute error is about 1.5e-7, which is why the tests
     * compare against SciPy to that tolerance and not to the last decimal place. For a p-value
     * read against 0.05, or printed to three figures, it is far finer than it needs to be; it is
     * not good enough to quote a p-value of 1e-9, and this does not.
     */
    public static double normalCdf(double x) {
        return 0.5 * (1 + erf(x / Math.sqrt(2)));
    }

    private static double erf(double x) {
        double sign = Math.signum(x);
        double z = Math.abs(x);
        double t = 1 / (1 + 0.3275911 * z);
        double y = 1 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t
                + 0.254829592) * t * Math.exp(-z * z);
        return sign * y;
    }

    /** The middle value, averaging the two in the middle of an even-sized sample. */
    public static double median(double[] values) {
        if (values.length == 0) {
            return Double.NaN;
        }
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        int middle = sorted.length / 2;
        return sorted.length % 2 == 1 ? sorted[middle] : (sorted[middle - 1] + sorted[middle]) / 2;
    }

    public static double mean(double[] values) {
        return values.length == 0 ? Double.NaN : Arrays.stream(values).sum() / values.length;
    }
}
