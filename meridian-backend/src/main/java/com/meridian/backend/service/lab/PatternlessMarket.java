package com.meridian.backend.service.lab;

/** Five years of a made-up share with nothing in it to find: the lab's control experiment. */
public final class PatternlessMarket {

    public static final int DAYS = 1260;
    /** About 19% a year, the size of move an ordinary large company makes. */
    private static final double DAILY_MOVE = 0.012;

    private PatternlessMarket() {
    }

    public static double[] closes(int seed) {
        return Dice.patternlessMarket(seed, DAYS, DAILY_MOVE);
    }
}
