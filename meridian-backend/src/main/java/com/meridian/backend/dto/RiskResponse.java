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
 * @param tail          what a bad day costs, and whether the history backs that up; null with too few days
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
        Tail tail,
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

    /**
     * The worst days, measured two ways and then tested. Percentages are positive losses: 2.00 means "down 2%".
     *
     * @param tailPercent         the share of days counted as the tail, in % (2.5 is the Basel market-risk level)
     * @param daysUsed            daily returns the figures are based on
     * @param daysNeeded          how many are needed before any of them is shown
     * @param observed            worked out from the days that actually happened
     * @param normal              worked out from a bell curve fitted to the same days, for comparison
     * @param tenDayShortfall     the observed shortfall scaled to ten days by the square root of time
     * @param backtest            how the figure fared against days it had not seen; null until there are enough days
     * @param backtestDaysNeeded  the days needed before a backtest is possible
     */
    public record Tail(BigDecimal tailPercent, int daysUsed, int daysNeeded, Estimate observed, Estimate normal,
                       BigDecimal tenDayShortfall, Backtest backtest, int backtestDaysNeeded) {
    }

    /**
     * @param valueAtRisk       the loss the tail starts at
     * @param expectedShortfall the average loss once inside the tail, never smaller than `valueAtRisk`
     */
    public record Estimate(BigDecimal valueAtRisk, BigDecimal expectedShortfall) {
    }

    /**
     * Three published tests of the forecast, each `true` when the history is consistent with it.
     *
     * @param days             days forecast from the window before them and then checked
     * @param breaches         days that fell further than the forecast
     * @param expectedBreaches how many were expected
     * @param windowDays       how many past days each forecast was based on
     * @param countStatistic   Kupiec's proportion-of-failures statistic
     * @param clusterStatistic Christoffersen's independence statistic
     * @param shortfallZ       Acerbi and Szekely's Z2, or null when nothing breached
     */
    public record Backtest(int days, int breaches, BigDecimal expectedBreaches, int windowDays,
                           BigDecimal countStatistic, boolean countOk,
                           BigDecimal clusterStatistic, boolean clusterOk,
                           BigDecimal shortfallZ, boolean shortfallOk) {
    }

    public enum CheckId { LARGEST_HOLDING, SPREAD, CRYPTO, FEES }

    /**
     * How a check came out.
     *
     * <p>Three states rather than two, because some of these cannot always be answered. A check
     * about how concentrated the money is has to look through any fund held, and a fund whose
     * constituents nobody has loaded is money the check cannot see into. Calling that a pass is
     * the comforting lie and calling it a failure is the alarming one; both claim to know
     * something. {@code UNKNOWN} says what is true, and the panel tells the reader what would
     * settle it.
     */
    public enum Verdict { PASSED, FAILED, UNKNOWN }

    /**
     * @param verdict how it came out; see {@link Verdict}
     * @param value   what was measured. For a check that sees through funds this is a floor: the
     *                true figure is at least this.
     * @param limit   the line it is judged against
     * @param symbol  the holding a check is about, or null
     * @param note    why a check could not be answered, or null when it could
     */
    public record Check(CheckId id, Verdict verdict, BigDecimal value, BigDecimal limit, String symbol,
                        String note) {

        public Check(CheckId id, Verdict verdict, BigDecimal value, BigDecimal limit, String symbol) {
            this(id, verdict, value, limit, symbol, null);
        }

        /** Kept so that anything reading the old shape still works; a verdict of UNKNOWN is not a pass. */
        public boolean passed() {
            return verdict == Verdict.PASSED;
        }
    }
}
