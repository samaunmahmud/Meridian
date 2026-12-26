package com.meridian.backend.service;

import com.meridian.backend.model.OrderType;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * What it costs to trade at the market, rather than at the last price on the screen.
 *
 * <p>A paper-trading app that fills every market order at the last traded price flatters its user:
 * in a real market a buy lifts the ask, a sell hits the bid, and a large order walks the book. Two
 * published models put a number on that from data Meridian already has.
 *
 * <ul>
 *   <li><b>The spread</b> comes from Corwin and Schultz (2012), <i>A Simple Way to Estimate Bid-Ask
 *       Spreads from Daily High and Low Prices</i>, Journal of Finance 67(2): the part of a day's
 *       high-low range caused by volatility grows with the length of the period while the part
 *       caused by the spread does not, so comparing one-day and two-day ranges separates them. A
 *       market order pays half of it.</li>
 *   <li><b>The volatility</b> in that law is the one left in the same high-low ranges once the
 *       spread is taken out of them: Corwin and Schultz write the expected squared range of one day
 *       and of two days in terms of the spread and the volatility, and solving the same two
 *       equations for the volatility instead gives it. López de Prado (2018, §19.3.4) derives it
 *       this way; it is named after Bekker and Parkinson.</li>
 *   <li><b>Market impact</b> comes from the square-root law, I = Y·σ·√(Q/V), with Q the order size,
 *       V the day's volume and σ the daily volatility. It holds across markets and decades (Tóth et
 *       al. 2011; Almgren et al. 2005), and a 2026 study of AAPL's order book puts Y near 0.7, which
 *       is the default here.</li>
 * </ul>
 *
 * <p>These are estimates, not quotes. Meridian's feed carries no bid, ask or depth, so the numbers
 * are modelled from the stock's own history and the model says which inputs it had. A limit order
 * pays neither: resting in the book is how the spread is earned rather than paid.
 *
 * <p>No Spring and no database: every method here is arithmetic over its arguments.
 */
public final class ExecutionCosts {

    /** Y in the square-root law. Of order one; 0.7 is the prefactor measured on AAPL's order book. */
    public static final BigDecimal IMPACT_Y = new BigDecimal("0.7");
    /** However wild the inputs, one order never moves its own fill by more than this much. */
    public static final BigDecimal MAX_COST_FRACTION = new BigDecimal("0.05");
    /** Below this the estimate is noise, so the spread is treated as one tick instead. */
    public static final BigDecimal MIN_SPREAD_FRACTION = new BigDecimal("0.0001");
    /** Pairs of days the spread is averaged over. Corwin and Schultz use a month; this is a month of trading. */
    public static final int SPREAD_DAYS = 21;

    private static final MathContext MC = new MathContext(20, RoundingMode.HALF_UP);
    private static final double K = 3 - 2 * Math.sqrt(2);
    private static final double K2 = Math.sqrt(8 / Math.PI);

    /** One trading day of the stock, as the price history saw it. */
    public record Day(LocalDate day, BigDecimal high, BigDecimal low, BigDecimal close) {
        public boolean usable() {
            return high != null && low != null && low.signum() > 0 && high.compareTo(low) >= 0;
        }
    }

    /**
     * What one market order costs, and why.
     *
     * @param referencePrice the last traded price, which is what the screen showed
     * @param fillPrice      what the order actually fills at
     * @param spreadCost     per share, from crossing half the spread
     * @param impactCost     per share, from the size of the order against the day's volume
     * @param basis          in plain words, which inputs the estimate had and which it lacked
     * @param capped         true when the model was reined in by {@link #MAX_COST_FRACTION}
     */
    public record Cost(BigDecimal referencePrice, BigDecimal fillPrice, BigDecimal spreadCost,
                       BigDecimal impactCost, BigDecimal totalCost, BigDecimal totalBps, String basis,
                       boolean capped) {

        /** What the whole order costs against filling at the reference price. */
        public BigDecimal totalFor(BigDecimal quantity) {
            return totalCost.multiply(quantity).setScale(4, RoundingMode.HALF_UP);
        }
    }

    private ExecutionCosts() {
    }

    /** β and γ for one pair of consecutive days, the two inputs both estimators are built from. */
    private record Pair(double beta, double gamma) {
    }

    /**
     * Every usable pair of consecutive days, with the second day of each shifted for the overnight
     * return as in section III.B of the paper: a day that opens clear of the previous close carries
     * a gap that belongs to neither the spread nor the day's own volatility, so when the second
     * day's low is above that close its range is lowered by the gap, and when its high is below it
     * the range is raised. Only one of the two can apply.
     */
    private static List<Pair> pairs(List<Day> days) {
        List<Pair> pairs = new ArrayList<>();
        if (days == null) {
            return pairs;
        }
        for (int i = 1; i < days.size(); i++) {
            Day first = days.get(i - 1);
            Day second = days.get(i);
            if (!first.usable() || !second.usable() || first.close() == null || first.close().signum() <= 0) {
                continue;
            }
            double previousClose = first.close().doubleValue();
            double shift = Math.max(previousClose - second.high().doubleValue(), 0)
                    - Math.max(second.low().doubleValue() - previousClose, 0);
            double secondHigh = second.high().doubleValue() + shift;
            double secondLow = second.low().doubleValue() + shift;
            if (secondLow <= 0) {
                continue;
            }
            double logFirst = Math.log(first.high().doubleValue() / first.low().doubleValue());
            double logSecond = Math.log(secondHigh / secondLow);
            double beta = logFirst * logFirst + logSecond * logSecond;
            double gammaLog = Math.log(Math.max(first.high().doubleValue(), secondHigh)
                    / Math.min(first.low().doubleValue(), secondLow));
            pairs.add(new Pair(beta, gammaLog * gammaLog));
        }
        return pairs;
    }

    /**
     * The proportional spread from a run of days, by Corwin and Schultz. A negative estimate for a
     * pair means its two-day range was wide against its single days, mostly from a move in the price
     * rather than a spread, and the paper sets those to zero. Returns null when no pair of usable
     * days exists.
     */
    public static BigDecimal spreadFrom(List<Day> days) {
        List<Pair> pairs = pairs(days);
        if (pairs.isEmpty()) {
            return null;
        }
        double total = 0;
        for (Pair pair : pairs) {
            double alpha = (Math.sqrt(2 * pair.beta()) - Math.sqrt(pair.beta())) / K - Math.sqrt(pair.gamma() / K);
            total += Math.max(2 * (Math.exp(alpha) - 1) / (1 + Math.exp(alpha)), 0);
        }
        return BigDecimal.valueOf(total / pairs.size()).setScale(8, RoundingMode.HALF_UP);
    }

    /**
     * The daily volatility left in the same ranges once the spread is taken out of them, as a
     * fraction of the price. This is the σ the square-root law wants: the stock's own movement, not
     * the cost of crossing the spread. Returns null when no pair of usable days exists.
     */
    public static Double volatilityFrom(List<Day> days) {
        List<Pair> pairs = pairs(days);
        if (pairs.isEmpty()) {
            return null;
        }
        double total = 0;
        for (Pair pair : pairs) {
            double sigma = (Math.sqrt(pair.beta() / 2) - Math.sqrt(pair.beta())) / (K2 * K)
                    + Math.sqrt(pair.gamma() / (K2 * K2 * K));
            total += Math.max(sigma, 0);
        }
        return total / pairs.size();
    }

    /**
     * The square-root law: Y·σ·√(Q/V) as a fraction of the price, where σ is the daily volatility
     * and V the day's volume. Null when either is missing, because a guessed volume is worse than
     * saying the impact is not known.
     */
    public static BigDecimal impactFraction(Double dailyVolatility, BigDecimal quantity, Long dayVolume) {
        if (dailyVolatility == null || dailyVolatility <= 0 || dayVolume == null || dayVolume <= 0
                || quantity == null || quantity.signum() <= 0) {
            return null;
        }
        double participation = quantity.doubleValue() / dayVolume;
        double impact = IMPACT_Y.doubleValue() * dailyVolatility * Math.sqrt(participation);
        return BigDecimal.valueOf(impact).setScale(8, RoundingMode.HALF_UP);
    }

    /**
     * The price a market order of this size fills at, with the cost broken into its two parts.
     * Costs are rounded away from the user, never towards: a model that rounds in the trader's
     * favour teaches the wrong lesson.
     *
     * @param spread          the proportional spread, or null when it could not be estimated
     * @param dailyVolatility the stock's daily volatility, or null
     * @param dayVolume       shares traded on the most recent day the feed reported, or null
     */
    public static Cost of(OrderType side, BigDecimal referencePrice, BigDecimal quantity,
                          BigDecimal spread, Double dailyVolatility, Long dayVolume) {
        BigDecimal halfSpread = spread == null ? null
                : spread.max(MIN_SPREAD_FRACTION).divide(BigDecimal.TWO, MC);
        BigDecimal impact = impactFraction(dailyVolatility, quantity, dayVolume);
        BigDecimal fraction = (halfSpread == null ? BigDecimal.ZERO : halfSpread)
                .add(impact == null ? BigDecimal.ZERO : impact);

        boolean capped = fraction.compareTo(MAX_COST_FRACTION) > 0;
        if (capped) {
            BigDecimal scale = MAX_COST_FRACTION.divide(fraction, MC);
            halfSpread = halfSpread == null ? null : halfSpread.multiply(scale, MC);
            impact = impact == null ? null : impact.multiply(scale, MC);
            fraction = MAX_COST_FRACTION;
        }

        RoundingMode awayFromTheUser = RoundingMode.UP;
        BigDecimal spreadCost = halfSpread == null ? BigDecimal.ZERO.setScale(4)
                : referencePrice.multiply(halfSpread).setScale(4, awayFromTheUser);
        BigDecimal impactCost = impact == null ? BigDecimal.ZERO.setScale(4)
                : referencePrice.multiply(impact).setScale(4, awayFromTheUser);
        BigDecimal totalCost = spreadCost.add(impactCost);
        BigDecimal fillPrice = side == OrderType.BUY ? referencePrice.add(totalCost)
                : referencePrice.subtract(totalCost).max(new BigDecimal("0.0001"));
        BigDecimal bps = referencePrice.signum() == 0 ? BigDecimal.ZERO.setScale(2)
                : totalCost.multiply(BigDecimal.valueOf(10_000)).divide(referencePrice, 2, RoundingMode.HALF_UP);

        return new Cost(referencePrice, fillPrice.setScale(4, RoundingMode.HALF_UP), spreadCost, impactCost,
                totalCost, bps, basis(spread, halfSpread, impact, capped), capped);
    }

    /** What a user needs to know about where the number came from, in one sentence. */
    private static String basis(BigDecimal spread, BigDecimal halfSpread, BigDecimal impact, boolean capped) {
        if (halfSpread == null && impact == null) {
            return "No spread or volume history for this ticker yet, so this fills at the last traded price.";
        }
        StringBuilder basis = new StringBuilder();
        if (halfSpread == null) {
            basis.append("The spread could not be estimated from this ticker's history. ");
        } else if (spread != null && spread.compareTo(MIN_SPREAD_FRACTION) < 0) {
            basis.append("The estimated spread was smaller than a basis point, so one basis point was used. ");
        } else {
            basis.append("Half the spread estimated from this ticker's daily high and low range. ");
        }
        basis.append(impact == null
                ? "The feed reports no volume for it, so the impact of the order's size is not included."
                : "Plus the square-root law for an order this size against the day's volume.");
        if (capped) {
            basis.append(" The estimate was capped at ").append(MAX_COST_FRACTION.movePointRight(2))
                    .append("% of the price.");
        }
        return basis.toString();
    }
}
