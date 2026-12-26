package com.meridian.backend.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * How bumpy the portfolio's ride has been, and how its money is spread now. Every percentage is in % and leaves out
 * deposits, withdrawals and currency moves. Null means "can't be worked out yet", never zero.
 *
 * @param dailyReturns  how many daily returns volatility, Sharpe and Sortino are (or would be) based on
 * @param daysNeeded    how many they need; below this they are null
 * @param riskFreeRate  the yearly rate, in %, that Sharpe and Sortino measure against
 * @param drawdown      null with fewer than two recorded values
 * @param benchmark     null when no ticker was asked for
 * @param checks        about today's holdings, whatever the range; empty when nothing is held
 */
public record RiskResponse(
        int dailyReturns,
        int daysNeeded,
        BigDecimal volatility,
        BigDecimal sharpe,
        BigDecimal sortino,
        BigDecimal riskFreeRate,
        Drawdown drawdown,
        Benchmark benchmark,
        List<Check> checks,
        Spread spread
) {
    /**
     * Whether the holdings are as spread out as their number makes them look, from how they
     * actually move rather than from counting them. Null when fewer than two have enough history.
     *
     * @param ratio              weighted average volatility over the portfolio's; 1 is no benefit
     * @param independentBets    the ratio squared: equal-sized uncorrelated holdings giving the same benefit
     * @param holdingsCounted    how many holdings had enough price history
     * @param portfolioVolatility annualised, as a percentage, from the weights and covariances
     * @param averageVolatility  the weighted average of the holdings', annualised
     * @param averageCorrelation the weight-weighted mean correlation between different holdings
     * @param closestPair        the two that move together most
     * @param skipped            holdings left out for want of history
     */
    public record Spread(BigDecimal ratio, BigDecimal independentBets, int holdingsCounted,
                         BigDecimal portfolioVolatility, BigDecimal averageVolatility,
                         BigDecimal averageCorrelation, Pair closestPair, List<String> skipped,
                         String summary) {
    }

    /** Two holdings and the correlation between them. */
    public record Pair(String a, String b, BigDecimal correlation) {
    }

    /** Percentages are zero or negative; the times are null when the value never fell. */
    public record Drawdown(BigDecimal max, Instant peakAt, Instant troughAt, Instant recoveredAt, BigDecimal current,
                           List<Point> points) {
    }

    public record Point(Instant at, BigDecimal value) {
    }

    /** `beta` and `volatility` are null until enough days have a price for this ticker. */
    public record Benchmark(String symbol, String name, BigDecimal beta, BigDecimal volatility) {
    }

    public enum CheckId { LARGEST_HOLDING, SPREAD, CRYPTO, FEES }

    /**
     * @param passed false when `value` is past `limit`
     * @param symbol the holding a check is about, or null
     */
    public record Check(CheckId id, boolean passed, BigDecimal value, BigDecimal limit, String symbol) {
    }
}
