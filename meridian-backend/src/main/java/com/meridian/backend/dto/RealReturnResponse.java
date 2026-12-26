package com.meridian.backend.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * What the money earned, next to how the investments did, next to what the same money would have
 * earned in the benchmark.
 *
 * <p>Three numbers that are routinely confused for one another. {@code timeWeighted} is what a fund
 * reports: the investments' own performance, with the effect of money arriving and leaving stripped
 * out. {@code moneyWeighted} is what the investor's capital actually compounded at, counting every
 * contribution on the day it was made. {@code matched} is the same contributions, on the same days,
 * put into the benchmark instead.
 *
 * <p>The difference between the first two is <strong>not</strong> a measure of good or bad timing,
 * and nothing here labels it as one — paying in regularly produces that difference all by itself.
 * The comparison that isolates the investor's own decisions is {@code moneyWeighted} against
 * {@code matched}, because both see identical contributions on identical dates.
 *
 * @param from           the day the window opens, which is when the account was opened
 * @param to             the day it closes
 * @param moneyWeighted  the annualised rate the money compounded at, or null when there isn't one
 * @param unique         false when the cash flows change sign more than once, so more than one rate
 *                       solves the equation and this is only the one that was found
 * @param timeWeighted   the investments' own annualised return over the same window, or null
 * @param matched        the same cash flows put into the benchmark, or null when it cannot be worked out
 * @param paidIn         every contribution, including the cash the account opened with
 * @param takenOut       every withdrawal
 * @param nowWorth       what the portfolio is worth today
 * @param profit         takenOut + nowWorth - paidIn. Always available, even when no rate is
 * @param notes          what the figures above cannot tell you, in plain words
 */
public record RealReturnResponse(
        LocalDate from,
        LocalDate to,
        BigDecimal moneyWeighted,
        boolean unique,
        BigDecimal timeWeighted,
        Matched matched,
        BigDecimal paidIn,
        BigDecimal takenOut,
        BigDecimal nowWorth,
        BigDecimal profit,
        String headline,
        List<String> notes
) {

    /**
     * The counterfactual: the investor's own contributions, on their own dates, in the benchmark.
     *
     * @param symbol        what it was compared against
     * @param name          the benchmark's name
     * @param moneyWeighted its annualised money-weighted return, directly comparable to the investor's
     * @param wouldBeWorth  what the portfolio would be worth now
     * @param difference    the investor's rate less the benchmark's, in percentage points
     * @param missed        contributions the price record does not reach back far enough to invest
     */
    public record Matched(
            String symbol,
            String name,
            BigDecimal moneyWeighted,
            BigDecimal wouldBeWorth,
            BigDecimal difference,
            int missed
    ) {
    }
}
