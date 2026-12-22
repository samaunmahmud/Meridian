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
        List<Check> checks
) {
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
