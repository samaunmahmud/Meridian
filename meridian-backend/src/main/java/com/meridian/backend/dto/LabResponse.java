package com.meridian.backend.dto;

import com.meridian.backend.service.lab.Rule;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * What a search in the strategy lab found, and whether to believe it. Codes and figures only: the
 * screen writes the sentences.
 *
 * @param verdict everything from {@code best} on is null when this is {@link Verdict#NOT_ENOUGH}
 * @param days    days the rules were scored on, after the slowest of them had warmed up
 */
public record LabResponse(Verdict verdict, int days, int daysNeeded, LocalDate from, LocalDate to, int tries,
                          BigDecimal costBps, Warnings warnings, Best best, Hold hold, Luck luck, Overfit overfit,
                          HoldOut holdOut) {

    public enum Verdict { NOT_ENOUGH, LUCK, PATTERN }

    /**
     * @param jumps days the price moved so far that an unadjusted share split is the likelier explanation
     * @param gaps  stretches of more than a week with no price, each counted as if it were one day's move
     */
    public record Warnings(List<Jump> jumps, int gaps) {
    }

    public record Jump(LocalDate date, BigDecimal changePercent) {
    }

    /** One rule by its settings, for the screen to put into words. */
    public record Setting(Rule.Family family, int first, int second, BigDecimal level) {
    }

    public record Best(Setting rule, BigDecimal sharpe, BigDecimal returnPercent, BigDecimal exposurePercent, int trades) {
    }

    /** Buying on the first day and doing nothing, over the same days and at the same cost. */
    public record Hold(BigDecimal sharpe, BigDecimal returnPercent) {
    }

    /**
     * @param bar        the p-value has to be at or under this, which is 5% shared between the searches
     * @param typicalBest the middle best Sharpe ratio from the same search on shuffled days
     * @param unusualBest the one only 1 in 20 of those searches beat
     */
    public record Luck(BigDecimal pValue, BigDecimal bar, int searches, int shuffles, BigDecimal typicalBest,
                       BigDecimal unusualBest, List<Try> curve) {
    }

    /** The best Sharpe ratio so far after this many tries, on these prices and on the shuffled ones. */
    public record Try(int tries, BigDecimal yours, BigDecimal shuffled) {
    }

    public record Overfit(BigDecimal probabilityPercent, BigDecimal lossPercent, BigDecimal medianLearning,
                          BigDecimal medianAfter, int splits) {
    }

    public record HoldOut(Setting rule, LocalDate splitDate, int splitDay, BigDecimal learning, BigDecimal after,
                          BigDecimal holdAfter, List<Point> curve) {
    }

    /** Percent gained since the first day. The date is null for a made-up market, which has none. */
    public record Point(int day, LocalDate date, BigDecimal rule, BigDecimal hold) {
    }
}
