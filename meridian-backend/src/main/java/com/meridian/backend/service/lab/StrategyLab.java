package com.meridian.backend.service.lab;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

/**
 * Tries every setting of a trading idea on one price history, and then asks whether the best of them
 * found something or was simply the luckiest of many.
 *
 * <p>The best of fifty backtests looks good on any data, including data with nothing in it. So the
 * winner's own figure is never the answer here. Three questions are asked of the search as a whole:
 *
 * <ol>
 *   <li><b>Could luck do this?</b> The days are put in a random order, which keeps every move the share
 *       made and destroys any pattern in when they came, and the whole search is run again. How often
 *       that does as well as the real history is an exact permutation p-value, whatever the shape of
 *       the returns and however alike the rules are.</li>
 *   <li><b>Does picking the past winner help?</b> The probability of backtest overfitting, by the
 *       combinatorially symmetric cross-validation of Bailey, Borwein, López de Prado and Zhu, "The
 *       Probability of Backtest Overfitting", Journal of Computational Finance 20(4), 2017.</li>
 *   <li><b>What happened next?</b> The rule that won the first 70% of the days, followed through the
 *       30% it had not seen.</li>
 * </ol>
 *
 * <p>No Spring, no database and no network, so all of it is checked against a Python reference.
 */
public final class StrategyLab {

    /** Blocks the history is cut into for the overfitting figure; the paper's own choice. */
    static final int BLOCKS = 16;
    /** Thirty days in each block. Fewer and a block's Sharpe ratio is mostly noise about noise. */
    public static final int MIN_DAYS = BLOCKS * 30;
    /** Enough that the smallest possible p-value, 1 in 500, is well under any bar the lab sets. */
    public static final int SHUFFLES = 499;
    static final double LEARNING_SHARE = 0.7;

    private static final int SHUFFLE_SEED = 20261226;
    private static final double NO_MOVEMENT = 1e-12;

    /** How one rule did: a yearly Sharpe ratio, what the money became, and how it got there. */
    public record Score(double sharpe, double growth, double exposure, int trades) {
    }

    /** Whether the search beat luck. The curves say how good "the best so far" looks after each try. */
    public record Luck(double pValue, double typicalBest, double unusualBest, double[] yours, double[] shuffled) {
    }

    /** What happened when the past winner was carried into days it was not picked on. */
    public record Overfit(double probability, double lossShare, double medianLearning, double medianAfter, int splits) {
    }

    /** One pass through time: pick on the first days, live with it for the rest. */
    public record HoldOut(int winner, int splitAt, double learning, double after, double holdAfter,
                          double[] growth, double[] holdGrowth) {
    }

    /**
     * @param firstDay the index of the close the first counted day starts from, after the warm-up
     * @param scores   one per rule, in the order they were tried
     */
    public record Report(int firstDay, int days, List<Rule> rules, List<Score> scores, int best, Score hold,
                         Luck luck, Overfit overfit, HoldOut holdOut) {
    }

    private StrategyLab() {
    }

    /** How many counted days these prices leave once the slowest rule has warmed up. */
    public static int countedDays(int closes, Collection<Rule.Family> families) {
        return Math.max(0, closes - 1 - warmUp(Rule.grid(families)));
    }

    /**
     * @param closes      daily closing prices, oldest first, all positive
     * @param cost        what each buy or sell costs, as a fraction of the amount traded
     * @param daysPerYear trading days in a year: 252 for shares, 365 for a market that never closes
     */
    public static Report run(double[] closes, Collection<Rule.Family> families, double cost, int daysPerYear) {
        List<Rule> rules = Rule.grid(families);
        if (rules.isEmpty()) {
            throw new IllegalArgumentException("Choose at least one idea to try");
        }
        int firstDay = warmUp(rules);
        int days = closes.length - 1 - firstDay;
        if (days < MIN_DAYS) {
            throw new IllegalArgumentException("Too few days to judge a search on");
        }

        // Every rule is scored over the same days. Letting quick rules start earlier would compare them
        // on different markets, and the overfitting figure needs their days to line up.
        double[][] returns = new double[rules.size()][];
        List<Score> scores = new ArrayList<>();
        for (int i = 0; i < rules.size(); i++) {
            boolean[] own = rules.get(i).positions(closes);
            returns[i] = returns(closes, own, firstDay, cost);
            scores.add(score(returns[i], own, firstDay, daysPerYear));
        }
        boolean[] always = new boolean[closes.length];
        Arrays.fill(always, true);
        double[] holding = returns(closes, always, firstDay, cost);

        double[] sharpes = scores.stream().mapToDouble(Score::sharpe).toArray();
        return new Report(firstDay, days, rules, scores, highest(sharpes), score(holding, always, firstDay, daysPerYear),
                luck(closes, rules, sharpes, firstDay, cost, daysPerYear),
                overfit(returns, daysPerYear),
                holdOut(returns, holding, daysPerYear));
    }

    /** What each day added, after costs. A change of mind at a close is paid for out of the day it opens. */
    static double[] returns(double[] closes, boolean[] own, int firstDay, double cost) {
        double[] result = new double[closes.length - 1 - firstDay];
        boolean before = false;
        for (int day = 0; day < result.length; day++) {
            int t = firstDay + day;
            double earned = own[t] ? closes[t + 1] / closes[t] - 1 : 0;
            result[day] = earned - (own[t] != before ? cost : 0);
            before = own[t];
        }
        return result;
    }

    private static Score score(double[] returns, boolean[] own, int firstDay, int daysPerYear) {
        double growth = 1;
        int owned = 0;
        int trades = 0;
        boolean before = false;
        for (int day = 0; day < returns.length; day++) {
            growth *= 1 + returns[day];
            boolean now = own[firstDay + day];
            owned += now ? 1 : 0;
            trades += now != before ? 1 : 0;
            before = now;
        }
        return new Score(sharpe(returns, 0, returns.length, daysPerYear), growth, owned / (double) returns.length, trades);
    }

    /** Average daily return over its own spread, scaled to a year. Cash is taken to earn nothing. */
    static double sharpe(double[] returns, int from, int to, int daysPerYear) {
        double sum = 0;
        double squares = 0;
        for (int i = from; i < to; i++) {
            sum += returns[i];
            squares += returns[i] * returns[i];
        }
        return sharpe(sum, squares, to - from, daysPerYear);
    }

    /** From the sums alone, so the overfitting figure can add blocks up instead of re-reading the days. */
    private static double sharpe(double sum, double squares, int days, int daysPerYear) {
        double variance = (squares - sum * sum / days) / (days - 1);
        // A rule that never traded has no spread. It earned nothing, so it scores nothing.
        return variance < NO_MOVEMENT * NO_MOVEMENT ? 0 : sum / days / Math.sqrt(variance) * Math.sqrt(daysPerYear);
    }

    private static Luck luck(double[] closes, List<Rule> rules, double[] observed, int firstDay, double cost,
                             int daysPerYear) {
        double[] moves = new double[closes.length - 1];
        for (int i = 0; i < moves.length; i++) {
            moves[i] = closes[i + 1] / closes[i];
        }
        double[] yours = runningBest(observed);
        double target = yours[yours.length - 1];

        Dice dice = new Dice(SHUFFLE_SEED);
        double[][] bests = new double[rules.size()][SHUFFLES];
        double[] shuffled = new double[closes.length];
        double[] sharpes = new double[rules.size()];
        int asGood = 0;
        for (int round = 0; round < SHUFFLES; round++) {
            // The warm-up days are shuffled too: the promise is that every ordering of the whole history
            // was equally likely, and holding some days still would break it.
            dice.shuffle(moves);
            shuffled[0] = closes[0];
            for (int i = 0; i < moves.length; i++) {
                shuffled[i + 1] = shuffled[i] * moves[i];
            }
            for (int i = 0; i < sharpes.length; i++) {
                double[] returns = returns(shuffled, rules.get(i).positions(shuffled), firstDay, cost);
                sharpes[i] = sharpe(returns, 0, returns.length, daysPerYear);
            }
            double[] running = runningBest(sharpes);
            for (int i = 0; i < running.length; i++) {
                bests[i][round] = running[i];
            }
            if (running[running.length - 1] >= target - NO_MOVEMENT) {
                asGood++;
            }
        }

        double[] typical = new double[rules.size()];
        for (int i = 0; i < typical.length; i++) {
            Arrays.sort(bests[i]);
            typical[i] = bests[i][SHUFFLES / 2];
        }
        double[] whole = bests[bests.length - 1];
        // The real ordering is itself one of the equally likely ones, so it counts on both sides. That is
        // what stops the answer ever being zero.
        return new Luck((asGood + 1.0) / (SHUFFLES + 1), typical[typical.length - 1],
                whole[(int) Math.ceil(0.95 * SHUFFLES) - 1], yours, typical);
    }

    private static double[] runningBest(double[] values) {
        double[] best = values.clone();
        for (int i = 1; i < best.length; i++) {
            best[i] = Math.max(best[i], best[i - 1]);
        }
        return best;
    }

    /**
     * Every way of choosing half the blocks to pick a winner on, judged on the other half.
     *
     * <p>The blocks are not in time order, and do not need to be: the question is whether being best on
     * some days says anything about being good on others.
     */
    static Overfit overfit(double[][] returns, int daysPerYear) {
        int rules = returns.length;
        int length = returns[0].length / BLOCKS;
        int skipped = returns[0].length - length * BLOCKS; // the oldest few, so the blocks come out equal
        double[][] sums = new double[rules][BLOCKS];
        double[][] squares = new double[rules][BLOCKS];
        double[] wholeSum = new double[rules];
        double[] wholeSquares = new double[rules];
        for (int rule = 0; rule < rules; rule++) {
            for (int block = 0; block < BLOCKS; block++) {
                for (int i = 0; i < length; i++) {
                    double r = returns[rule][skipped + block * length + i];
                    sums[rule][block] += r;
                    squares[rule][block] += r * r;
                }
                wholeSum[rule] += sums[rule][block];
                wholeSquares[rule] += squares[rule][block];
            }
        }

        int half = length * BLOCKS / 2;
        int splits = 0;
        int overfitted = 0;
        int losses = 0;
        List<Double> learning = new ArrayList<>();
        List<Double> after = new ArrayList<>();
        double[] in = new double[rules];
        double[] out = new double[rules];
        for (int chosen = 0; chosen < 1 << BLOCKS; chosen++) {
            if (Integer.bitCount(chosen) != BLOCKS / 2) {
                continue;
            }
            for (int rule = 0; rule < rules; rule++) {
                double sum = 0;
                double square = 0;
                for (int block = 0; block < BLOCKS; block++) {
                    if ((chosen >> block & 1) == 1) {
                        sum += sums[rule][block];
                        square += squares[rule][block];
                    }
                }
                in[rule] = sharpe(sum, square, half, daysPerYear);
                out[rule] = sharpe(wholeSum[rule] - sum, wholeSquares[rule] - square, half, daysPerYear);
            }
            int winner = highest(in);
            splits++;
            overfitted += rank(out, winner) <= (rules + 1) / 2.0 ? 1 : 0;
            losses += out[winner] < 0 ? 1 : 0;
            learning.add(in[winner]);
            after.add(out[winner]);
        }
        return new Overfit(overfitted / (double) splits, losses / (double) splits, median(learning), median(after), splits);
    }

    /** 1 for the worst. Rules that tie share the middle of the places they take up. */
    private static double rank(double[] values, int which) {
        int below = 0;
        int level = 0;
        for (double value : values) {
            if (Math.abs(value - values[which]) <= NO_MOVEMENT) {
                level++;
            } else if (value < values[which]) {
                below++;
            }
        }
        return below + (level + 1) / 2.0;
    }

    private static HoldOut holdOut(double[][] returns, double[] holding, int daysPerYear) {
        int days = holding.length;
        int splitAt = (int) Math.floor(days * LEARNING_SHARE);
        double[] learned = new double[returns.length];
        for (int i = 0; i < returns.length; i++) {
            learned[i] = sharpe(returns[i], 0, splitAt, daysPerYear);
        }
        int winner = highest(learned);
        return new HoldOut(winner, splitAt, learned[winner], sharpe(returns[winner], splitAt, days, daysPerYear),
                sharpe(holding, splitAt, days, daysPerYear), growth(returns[winner]), growth(holding));
    }

    /** What 1 became, starting at 1 before the first day. */
    private static double[] growth(double[] returns) {
        double[] value = new double[returns.length + 1];
        value[0] = 1;
        for (int i = 0; i < returns.length; i++) {
            value[i + 1] = value[i] * (1 + returns[i]);
        }
        return value;
    }

    /** The first of the highest. Rules that never differ would otherwise swap places on rounding. */
    private static int highest(double[] values) {
        int best = 0;
        for (int i = 1; i < values.length; i++) {
            if (values[i] > values[best] + NO_MOVEMENT) {
                best = i;
            }
        }
        return best;
    }

    private static double median(List<Double> values) {
        double[] sorted = values.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        int middle = sorted.length / 2;
        return sorted.length % 2 == 1 ? sorted[middle] : (sorted[middle - 1] + sorted[middle]) / 2;
    }

    private static int warmUp(List<Rule> rules) {
        return rules.stream().mapToInt(Rule::warmUp).max().orElse(0);
    }
}
