package com.meridian.backend.service.lab;

/**
 * Repeatable randomness that Java, JavaScript and Python can all reproduce bit for bit.
 *
 * <p>{@code java.util.Random} would do the job in Java, but the browser demo and the Python reference
 * could not follow it, and then nothing could check that the three of them shuffle the same way. So
 * this is Marsaglia's xorshift32 ("Xorshift RNGs", Journal of Statistical Software 8(14), 2003) with
 * his 13, 17, 5 triple: three shifts on one 32-bit integer.
 *
 * <p>The seed is fixed on purpose. A test that gave a different answer each time it was run could be
 * run until it gave the one somebody wanted.
 */
final class Dice {

    private static final double TWO_TO_32 = 4294967296.0;

    private int state;

    Dice(int seed) {
        // Neighbouring small seeds start out looking alike, so they are spread across the 32 bits first.
        // Zero is the one state xorshift can never leave.
        state = seed * 0x9E3779B1;
        if (state == 0) {
            state = 0x9E3779B1;
        }
        for (int i = 0; i < 8; i++) {
            next();
        }
    }

    /** Uniform on (0, 1): never exactly zero, so its logarithm is always finite. */
    double next() {
        state ^= state << 13;
        state ^= state >>> 17;
        state ^= state << 5;
        return Integer.toUnsignedLong(state) / TWO_TO_32;
    }

    /** One draw from the standard normal, by Box and Muller. The second of the pair is not used. */
    double normal() {
        double radius = Math.sqrt(-2 * Math.log(next()));
        return radius * Math.cos(2 * Math.PI * next());
    }

    /** Fisher and Yates: every ordering equally likely, which is what makes the shuffle test exact. */
    void shuffle(double[] values) {
        for (int i = values.length - 1; i > 0; i--) {
            int j = (int) Math.floor(next() * (i + 1));
            double held = values[i];
            values[i] = values[j];
            values[j] = held;
        }
    }

    /**
     * Prices from a market with nothing in it to find.
     *
     * <p>Each day's percentage move is independent and averages exactly zero, so no rule that decides
     * from the past can have an edge. Whatever a search turns up in here is luck by construction.
     */
    static double[] patternlessMarket(int seed, int days, double dailyMove) {
        Dice dice = new Dice(seed);
        double[] closes = new double[days];
        closes[0] = 100;
        for (int i = 1; i < days; i++) {
            closes[i] = closes[i - 1] * (1 + dailyMove * dice.normal());
        }
        return closes;
    }
}
