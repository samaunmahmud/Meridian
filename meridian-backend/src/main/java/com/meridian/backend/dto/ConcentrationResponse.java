package com.meridian.backend.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * What the portfolio actually owns once its funds are opened up.
 *
 * @param invested      the money in positions, cash excluded
 * @param seenThrough   the percentage of that money attributed to a named company
 * @param unattributed  the rest: money inside funds whose constituents are not on record
 * @param positions     how many lines the holder sees
 * @param holdsAtLeast  the low end of the effective number of holdings
 * @param holdsAtMost   the high end. Equal to the low end only when every fund is fully known.
 * @param certain       whether the two ends have met
 * @param exposures     every company, largest share first
 * @param overlaps      pairs of funds held together and the weight they are known to share
 * @param funds         what is on record for each fund held, and what is missing
 * @param finding       the one thing worth saying about the concentration, or null if nothing
 *                      stands out. Separate from {@code headline} so a screen that already shows
 *                      the spread does not print it twice.
 */
public record ConcentrationResponse(BigDecimal invested,
                                    BigDecimal seenThrough,
                                    BigDecimal unattributed,
                                    int positions,
                                    BigDecimal holdsAtLeast,
                                    BigDecimal holdsAtMost,
                                    boolean certain,
                                    List<Exposure> exposures,
                                    List<Overlap> overlaps,
                                    List<FundCover> funds,
                                    String finding,
                                    String headline,
                                    String limitation) {

    /**
     * @param share  a floor: the true share is at least this, because the unattributed money could
     *               hold more of the same company
     * @param inside what is held through funds rather than bought directly
     * @param twice  held directly and again inside a fund
     */
    public record Exposure(String symbol,
                           String name,
                           BigDecimal share,
                           BigDecimal value,
                           BigDecimal direct,
                           BigDecimal inside,
                           boolean twice) {
    }

    public record Overlap(String one, String other, BigDecimal atLeastShared) {
    }

    /**
     * @param covered   the percentage of the fund its loaded constituents account for
     * @param asOf      the date the provider published that list, or null if nothing is loaded
     * @param companies how many constituents are on record
     */
    public record FundCover(String symbol,
                            String name,
                            BigDecimal covered,
                            LocalDate asOf,
                            String source,
                            int companies) {
    }
}
