package com.meridian.backend.service;

import java.time.Instant;
import java.util.List;

/**
 * The arithmetic behind the risk report, on plain numbers so it can be checked by hand. Returns are fractions
 * (0.01 is 1%). Anything that cannot be worked out (too few numbers, or nothing ever moved) is null, never zero:
 * "no risk" and "don't know" are different answers.
 */
public final class RiskMath {

    /** Trading days in a year, the usual factor for turning a daily figure into a yearly one. */
    public static final int TRADING_DAYS = 252;
    // Below this a spread is rounding noise from equal returns, not movement, and dividing by it means nothing.
    private static final double NO_MOVEMENT = 1e-12;

    private RiskMath() {
    }

    /**
     * The deepest fall from a high, and where things stand now. Percentages are zero or negative.
     *
     * @param recoveredAt the first moment back at the old high, or null while still below it
     * @param series      how far below the highest value so far each point was, in %
     */
    public record Drawdown(double maxPercent, Instant peakAt, Instant troughAt, Instant recoveredAt,
                           double currentPercent, double[] series) {
    }

    /**
     * @param times  oldest first
     * @param growth the value of 1 invested, at each time
     */
    public static Drawdown drawdown(List<Instant> times, double[] growth) {
        if (growth.length < 2) return null;
        double[] series = new double[growth.length];
        int peak = 0;
        int maxPeak = 0;
        int maxTrough = 0;
        for (int i = 0; i < growth.length; i++) {
            if (growth[i] >= growth[peak]) peak = i;
            series[i] = growth[peak] > 0 ? (growth[i] / growth[peak] - 1) * 100 : 0;
            if (series[i] < series[maxTrough]) {
                maxTrough = i;
                maxPeak = peak;
            }
        }
        double current = series[series.length - 1];
        if (series[maxTrough] == 0) return new Drawdown(0, null, null, null, current, series);
        Instant recovered = null;
        for (int i = maxTrough + 1; i < growth.length && recovered == null; i++) {
            if (growth[i] >= growth[maxPeak]) recovered = times.get(i);
        }
        return new Drawdown(series[maxTrough], times.get(maxPeak), times.get(maxTrough), recovered, current, series);
    }

    /** How much the daily returns spread around their average (sample standard deviation), as a yearly fraction. */
    public static Double annualVolatility(double[] daily) {
        if (daily.length < 2) return null;
        double mean = mean(daily);
        double squares = 0;
        for (double r : daily) squares += (r - mean) * (r - mean);
        return Math.sqrt(squares / (daily.length - 1)) * Math.sqrt(TRADING_DAYS);
    }

    /** Yearly return above the risk-free rate for each unit of volatility. */
    public static Double sharpe(double[] daily, double riskFreeYearly) {
        return ratio(daily, riskFreeYearly, annualVolatility(daily));
    }

    /** Like Sharpe, but only days below the risk-free rate count as risk: a big day up is not held against you. */
    public static Double sortino(double[] daily, double riskFreeYearly) {
        if (daily.length < 2) return null;
        double floor = riskFreeYearly / TRADING_DAYS;
        double squares = 0;
        for (double r : daily) {
            double below = Math.min(0, r - floor);
            squares += below * below;
        }
        return ratio(daily, riskFreeYearly, Math.sqrt(squares / daily.length) * Math.sqrt(TRADING_DAYS));
    }

    /** How far the portfolio tends to move when the benchmark moves 1%. The arrays hold the same days. */
    public static Double beta(double[] portfolio, double[] benchmark) {
        if (portfolio.length != benchmark.length) throw new IllegalArgumentException("Returns must cover the same days");
        if (portfolio.length < 2) return null;
        double meanP = mean(portfolio);
        double meanB = mean(benchmark);
        double together = 0;
        double alone = 0;
        for (int i = 0; i < portfolio.length; i++) {
            together += (portfolio[i] - meanP) * (benchmark[i] - meanB);
            alone += (benchmark[i] - meanB) * (benchmark[i] - meanB);
        }
        return alone < NO_MOVEMENT * NO_MOVEMENT ? null : together / alone;
    }

    /**
     * How many equal-sized holdings would be as spread out as these (one over the sum of squared shares).
     * Ten stocks with 90% in one of them count as barely more than one.
     */
    public static Double effectiveHoldings(double[] values) {
        double total = 0;
        for (double v : values) total += v;
        if (total <= 0) return null;
        double squares = 0;
        for (double v : values) squares += (v / total) * (v / total);
        return 1 / squares;
    }

    private static Double ratio(double[] daily, double riskFreeYearly, Double risk) {
        if (risk == null || risk < NO_MOVEMENT) return null;
        return (mean(daily) * TRADING_DAYS - riskFreeYearly) / risk;
    }

    private static double mean(double[] values) {
        double sum = 0;
        for (double v : values) sum += v;
        return sum / values.length;
    }
}
