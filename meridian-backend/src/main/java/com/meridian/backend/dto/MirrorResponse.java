package com.meridian.backend.dto;

import java.util.List;

/**
 * What your own trade log says about how you trade.
 *
 * <p>Every claim carries the evidence behind it and a p-value, because a behaviour report that
 * cannot be checked is a horoscope. Where there is not enough trading to say anything, the figures
 * are null and the summary says why.
 *
 * @param closedPositions how many lots have been bought and sold, which decides whether any of
 *                        this means anything yet
 * @param headline        the one or two things that stand out, or that nothing does
 * @param limitation      what a paper account cannot measure, said every time
 */
public record MirrorResponse(
        int closedPositions,
        String headline,
        Disposition disposition,
        HoldTimes holdTimes,
        WhatHappenedNext whatHappenedNext,
        Activity activity,
        String limitation
) {

    /**
     * Odean's two rates: the share of available gains you took, against the share of losses.
     *
     * @param ratio     PGR / PLR. Above 1 is the disposition effect. Null when it cannot be formed
     * @param reference what the same ratio came to across 10,000 real brokerage accounts
     */
    public record Disposition(int gainsRealised, int gainsAvailable, int lossesRealised, int lossesAvailable,
                              Double pgr, Double plr, Double ratio, int saleDays, double pValue,
                              boolean significant, double reference, String summary) {
    }

    /** @param ratio median loser hold over median winner hold; above 1 is the usual direction */
    public record HoldTimes(int winners, int losers, Double medianWinnerHours, Double medianLoserHours,
                            Double ratio, double pValue, boolean significant, String summary) {
    }

    /** @param cost what the habit was worth over this stretch, in proportion */
    public record WhatHappenedNext(int soldWinners, int keptLosers, Double soldWinnersReturn,
                                   Double keptLosersReturn, Double cost, int days, String summary) {
    }

    /** @param firstBasketHeld what the first basket bought would be worth now, left alone */
    public record Activity(int fills, double daysActive, double tradesPerMonth, double turnover,
                           Double firstBasketHeld, String summary) {
    }
}
