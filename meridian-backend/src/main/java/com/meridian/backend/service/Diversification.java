package com.meridian.backend.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Whether a portfolio is as spread out as the number of holdings makes it look.
 *
 * <p>Counting holdings, even by weight, answers the wrong question. Five positions split evenly
 * looks like five bets; if all five are American technology shares that fall together, it is closer
 * to one. The existing spread check uses the inverse Herfindahl of the weights, which cannot see
 * that, because it never looks at how the holdings actually move.
 *
 * <p>This does. From the same daily prices the risk report already keeps, it works out each
 * holding's own volatility, the correlation between every pair, and the portfolio's volatility from
 * the weights and covariances rather than from its value history — so it answers "given these
 * holdings" rather than "given what happened". Out of that come two figures:
 *
 * <ul>
 *   <li>the <b>diversification ratio</b> — the weighted average of the holdings' volatilities
 *       divided by the portfolio's. One means they move as a single thing and nothing is being
 *       diversified; higher is more. Choueifaty and Coignard, "Toward Maximum Diversification",
 *       Journal of Portfolio Management 35:1 (2008), where the ratio is defined and maximised.</li>
 *   <li>the <b>number of independent bets</b> — the ratio squared: how many uncorrelated holdings
 *       of equal size would give the same benefit. That is the figure to put next to the count of
 *       holdings, and the gap between them is the whole point.</li>
 * </ul>
 *
 * <p>Pure arithmetic: no database and no Spring, so the figures can be checked against an
 * independent implementation. They are, in the tests, against numpy.
 */
public final class Diversification {

    /** Fewer daily returns than this say nothing dependable about a correlation. */
    public static final int MIN_RETURNS = 20;

    /** Trading days in a year, for turning a daily standard deviation into an annual one. */
    public static final double TRADING_DAYS = 252;

    private Diversification() {
    }

    /**
     * One holding's share of the portfolio and its recent closes, oldest first.
     *
     * @param symbol what it is
     * @param weight its share of the portfolio's value, 0 to 1
     * @param closes its daily closing prices, oldest first
     */
    public record Holding(String symbol, double weight, List<Double> closes) {
    }

    /** Two holdings and the correlation between them. */
    public record Pair(String a, String b, BigDecimal correlation) {
    }

    /**
     * What the numbers say.
     *
     * @param ratio              weighted average volatility ÷ portfolio volatility; 1 is no benefit.
     *                           Capped at the square root of the holdings counted: holdings that move
     *                           against each other send it to the millions, which is a hedge rather
     *                           than a spread and is said as such in the summary.
     * @param independentBets    the ratio squared: equal-sized uncorrelated holdings giving the same benefit
     * @param holdingsCounted    how many holdings had enough history to be used
     * @param portfolioVol       annualised, as a percentage
     * @param averageVol         the weighted average of the holdings', annualised, as a percentage
     * @param averageCorrelation the weight-weighted mean correlation between different holdings
     * @param closestPair        the two that move together most, and by how much; null with one pair or none
     * @param skipped            holdings left out for want of history, so the figure is read honestly
     */
    public record Spread(BigDecimal ratio, BigDecimal independentBets, int holdingsCounted,
                         BigDecimal portfolioVol, BigDecimal averageVol, BigDecimal averageCorrelation,
                         Pair closestPair, List<String> skipped, String summary) {
    }

    /**
     * Works the spread out.
     *
     * @return null when fewer than two holdings have enough history: there is nothing to say about
     *         how one thing moves with itself
     */
    public static Spread of(List<Holding> holdings) {
        List<String> skipped = new ArrayList<>();
        List<String> symbols = new ArrayList<>();
        List<double[]> returns = new ArrayList<>();
        List<Double> rawWeights = new ArrayList<>();

        for (Holding holding : holdings) {
            double[] daily = dailyReturns(holding.closes());
            if (daily.length < MIN_RETURNS || holding.weight() <= 0) {
                skipped.add(holding.symbol());
                continue;
            }
            symbols.add(holding.symbol());
            returns.add(daily);
            rawWeights.add(holding.weight());
        }
        if (symbols.size() < 2) {
            return null;
        }

        // The runs must line up day for day, so every one is cut to the shortest.
        int days = returns.stream().mapToInt(run -> run.length).min().orElseThrow();
        for (int i = 0; i < returns.size(); i++) {
            double[] full = returns.get(i);
            returns.set(i, Arrays.copyOfRange(full, full.length - days, full.length));
        }
        // The weights are rescaled over what is left, so they still add to one.
        double total = rawWeights.stream().mapToDouble(Double::doubleValue).sum();
        double[] weights = new double[rawWeights.size()];
        for (int i = 0; i < weights.length; i++) {
            weights[i] = rawWeights.get(i) / total;
        }

        double[] vols = new double[symbols.size()];
        for (int i = 0; i < vols.length; i++) {
            vols[i] = standardDeviation(returns.get(i));
        }

        double variance = 0;
        double weightedCorrelation = 0;
        double correlationWeight = 0;
        Pair closest = null;
        for (int i = 0; i < symbols.size(); i++) {
            for (int j = 0; j < symbols.size(); j++) {
                double covariance = covariance(returns.get(i), returns.get(j));
                variance += weights[i] * weights[j] * covariance;
                if (i >= j) {
                    continue;
                }
                double correlation = correlationOf(covariance, vols[i], vols[j]);
                double pairWeight = weights[i] * weights[j];
                weightedCorrelation += correlation * pairWeight;
                correlationWeight += pairWeight;
                if (closest == null || correlation > closest.correlation().doubleValue()) {
                    closest = new Pair(symbols.get(i), symbols.get(j), round(correlation, 2));
                }
            }
        }

        double portfolioVol = Math.sqrt(Math.max(0, variance));
        double averageVol = 0;
        for (int i = 0; i < vols.length; i++) {
            averageVol += weights[i] * vols[i];
        }
        double meanCorrelation = correlationWeight <= 0 ? 0 : weightedCorrelation / correlationWeight;

        // Three cases, and the difference between the last two is the whole reason for the cap.
        //
        // Nothing moved at all: there is no benefit to measure, so the ratio is 1.
        //
        // The holdings moved but cancel out: the division is by a volatility of nothing or nearly
        // nothing and the ratio runs away into the millions. Arithmetically true, useless to read,
        // and not diversification anyway — it is a hedge, and it is called one.
        //
        // Anything in between: the ratio as defined.
        boolean nothingMoved = averageVol <= 0;
        boolean cancelsOut = !nothingMoved && portfolioVol <= averageVol / Math.sqrt(symbols.size());
        double rawRatio = portfolioVol <= 0 ? Double.POSITIVE_INFINITY : averageVol / portfolioVol;
        double ratio = nothingMoved ? 1 : Math.min(rawRatio, Math.sqrt(symbols.size()));
        boolean hedged = cancelsOut;
        // You cannot hold more independent things than you hold, so the count stops there.
        double bets = nothingMoved ? 1 : Math.min(rawRatio * rawRatio, symbols.size());

        return new Spread(round(ratio, 2), round(bets, 1), symbols.size(),
                percent(portfolioVol * Math.sqrt(TRADING_DAYS)), percent(averageVol * Math.sqrt(TRADING_DAYS)),
                round(meanCorrelation, 2), closest, List.copyOf(skipped),
                summarise(bets, symbols.size(), meanCorrelation, closest, skipped, hedged));
    }

    private static String summarise(double bets, int counted, double meanCorrelation, Pair closest,
                                    List<String> skipped, boolean hedged) {
        String spread = hedged
                ? "These " + counted + " holdings move against each other, so they largely cancel out. That is a"
                + " hedge rather than a spread: it steadies the total, but there is little left to grow."
                : bets >= counted * 0.8
                ? "These " + counted + " holdings pull in different enough directions to be worth holding separately."
                : "These " + counted + " holdings behave like about " + round(bets, 1).toPlainString()
                + " independent ones: they move together more than their number suggests.";
        String together = closest == null ? ""
                : " " + closest.a() + " and " + closest.b() + " move together most (correlation "
                + closest.correlation().toPlainString() + "); the average pair is "
                + round(meanCorrelation, 2).toPlainString() + ".";
        String missing = skipped.isEmpty() ? ""
                : " Left out for want of price history: " + String.join(", ", skipped) + ".";
        return spread + together + missing;
    }

    /** Day-on-day simple returns from closes, oldest first. */
    static double[] dailyReturns(List<Double> closes) {
        if (closes == null || closes.size() < 2) {
            return new double[0];
        }
        List<Double> out = new ArrayList<>(closes.size() - 1);
        for (int i = 1; i < closes.size(); i++) {
            double before = closes.get(i - 1);
            if (before > 0) {
                out.add(closes.get(i) / before - 1);
            }
        }
        double[] array = new double[out.size()];
        for (int i = 0; i < array.length; i++) {
            array[i] = out.get(i);
        }
        return array;
    }

    /** The sample standard deviation, dividing by n−1, as every statistics package does. */
    static double standardDeviation(double[] values) {
        return Math.sqrt(covariance(values, values));
    }

    /** The sample covariance of two equally long runs. */
    static double covariance(double[] a, double[] b) {
        int n = a.length;
        if (n < 2) {
            return 0;
        }
        double meanA = mean(a);
        double meanB = mean(b);
        double sum = 0;
        for (int i = 0; i < n; i++) {
            sum += (a[i] - meanA) * (b[i] - meanB);
        }
        return sum / (n - 1);
    }

    /** Pearson's correlation. Something that never moves is treated as uncorrelated, not undefined. */
    static double correlationOf(double covariance, double volA, double volB) {
        double denominator = volA * volB;
        return denominator <= 0 ? 0 : Math.max(-1, Math.min(1, covariance / denominator));
    }

    private static double mean(double[] values) {
        double sum = 0;
        for (double value : values) {
            sum += value;
        }
        return sum / values.length;
    }

    private static BigDecimal percent(double fraction) {
        return round(fraction * 100, 2);
    }

    private static BigDecimal round(double value, int places) {
        return BigDecimal.valueOf(value).setScale(places, RoundingMode.HALF_UP);
    }
}
