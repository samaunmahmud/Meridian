package com.meridian.backend.service.lab;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * One trading rule with its settings filled in: own the share, or sit in cash.
 *
 * <p>A rule's answer for a day may use that day's close and anything before it, and nothing after it.
 * The return it then earns is the next day's. Getting this wrong by a single day is the commonest way
 * a backtest lies, so a test cuts the future off at random points and checks no past answer changes.
 */
public record Rule(Family family, int first, int second, double level) {

    /** The ideas most retail strategies are built from, each tried at the settings people actually try. */
    public enum Family {
        /** Own it while its short average is above its long one. */
        TREND,
        /** Own it while it is higher than it was some days ago. */
        MOMENTUM,
        /** Buy when it falls unusually far below its average, sell when it gets back there. */
        REVERSION,
        /** Buy on a new high, sell on a new low. */
        BREAKOUT
    }

    /** Two averages this close, relative to their size, are equal: the rest is floating-point dust. */
    private static final double DUST = 1e-12;
    /** A spread under a millionth of the price is what is left of rounding when the price stands still. */
    private static final double STILL = 1e-6;

    /** Every setting of every chosen idea, always in the same order. This is the search. */
    public static List<Rule> grid(Collection<Family> chosen) {
        List<Rule> rules = new ArrayList<>();
        for (Family family : Family.values()) {
            if (chosen.contains(family)) {
                addAll(family, rules);
            }
        }
        return rules;
    }

    private static void addAll(Family family, List<Rule> rules) {
        switch (family) {
            case TREND -> {
                for (int slow : new int[]{50, 100, 150, 200}) {
                    for (int fast : new int[]{5, 10, 15, 20, 30, 50}) {
                        if (fast < slow) {
                            rules.add(new Rule(family, fast, slow, 0));
                        }
                    }
                }
            }
            case MOMENTUM -> {
                for (int back : new int[]{10, 20, 40, 60, 90, 120, 150, 200}) {
                    rules.add(new Rule(family, back, 0, 0));
                }
            }
            case REVERSION -> {
                for (int days : new int[]{10, 20, 40, 60}) {
                    for (double level : new double[]{1, 1.5, 2}) {
                        rules.add(new Rule(family, days, 0, level));
                    }
                }
            }
            case BREAKOUT -> {
                for (int high : new int[]{10, 20, 40, 60, 100}) {
                    for (int low : new int[]{5, 10, 20}) {
                        if (low < high) {
                            rules.add(new Rule(family, high, low, 0));
                        }
                    }
                }
            }
        }
    }

    /** The first day (counting from 0) this rule has enough history to answer on. */
    int warmUp() {
        return switch (family) {
            case TREND -> second - 1;
            case REVERSION -> first - 1;
            case MOMENTUM, BREAKOUT -> first;
        };
    }

    /** For each day, whether the share is owned from that day's close to the next. */
    boolean[] positions(double[] closes) {
        return switch (family) {
            case TREND -> trend(closes);
            case MOMENTUM -> momentum(closes);
            case REVERSION -> reversion(closes);
            case BREAKOUT -> breakout(closes);
        };
    }

    private boolean[] trend(double[] closes) {
        boolean[] own = new boolean[closes.length];
        double fast = 0;
        double slow = 0;
        for (int t = 0; t < closes.length; t++) {
            fast += closes[t] - (t >= first ? closes[t - first] : 0);
            slow += closes[t] - (t >= second ? closes[t - second] : 0);
            own[t] = t >= warmUp() && fast / first > slow / second * (1 + DUST);
        }
        return own;
    }

    private boolean[] momentum(double[] closes) {
        boolean[] own = new boolean[closes.length];
        for (int t = first; t < closes.length; t++) {
            own[t] = closes[t] > closes[t - first];
        }
        return own;
    }

    private boolean[] reversion(double[] closes) {
        boolean[] own = new boolean[closes.length];
        boolean owning = false;
        double sum = 0;
        double squares = 0;
        for (int t = 0; t < closes.length; t++) {
            double leaving = t >= first ? closes[t - first] : 0;
            sum += closes[t] - leaving;
            squares += closes[t] * closes[t] - leaving * leaving;
            if (t < warmUp()) {
                continue;
            }
            double mean = sum / first;
            double spread = Math.sqrt(Math.max(0, squares / first - mean * mean));
            // A price that has not moved is at its average, not infinitely far from it.
            double away = spread < STILL * mean ? 0 : (closes[t] - mean) / spread;
            if (away <= -level) {
                owning = true;
            } else if (away >= 0) {
                owning = false;
            }
            own[t] = owning;
        }
        return own;
    }

    private boolean[] breakout(double[] closes) {
        boolean[] own = new boolean[closes.length];
        double[] high = extreme(closes, first, 1);
        double[] low = extreme(closes, second, -1);
        boolean owning = false;
        for (int t = first; t < closes.length; t++) {
            if (closes[t] > high[t]) {
                owning = true;
            } else if (closes[t] < low[t]) {
                owning = false;
            }
            own[t] = owning;
        }
        return own;
    }

    /**
     * The highest close (or, with {@code sign} -1, the lowest) of the {@code days} before each day, not
     * counting the day itself: a price is always at least as high as a window that includes it.
     *
     * <p>Keeps only the days that could still be the answer, best first, so each day is added once and
     * dropped once however long the window is. The shuffle test runs this thousands of times.
     */
    private static double[] extreme(double[] closes, int days, int sign) {
        double[] best = new double[closes.length];
        int[] waiting = new int[closes.length];
        int head = 0;
        int tail = 0;
        for (int t = 1; t < closes.length; t++) {
            while (tail > head && sign * closes[waiting[tail - 1]] <= sign * closes[t - 1]) {
                tail--;
            }
            waiting[tail++] = t - 1;
            if (waiting[head] < t - days) {
                head++;
            }
            best[t] = closes[waiting[head]];
        }
        return best;
    }
}
