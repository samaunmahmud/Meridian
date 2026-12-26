package com.meridian.backend.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * Whether the stops on the open orders are far enough away to survive each share's own movement.
 *
 * <p>A stop inside the range a share routinely covers in a day is not protection; it is a
 * near-certain exit at a time nothing has gone wrong.
 *
 * @param stops     one per open order carrying a stop, the most exposed first
 * @param insideTheNoise how many are more likely than not to be touched by ordinary movement
 * @param days      the holding period the figures are over
 * @param limitation what these figures cannot tell you
 */
public record StopCheckResponse(List<Stop> stops, int insideTheNoise, int days, String headline, String limitation) {

    /**
     * @param modelChance      the chance of touching it under a random walk with no trend, 0 to 100
     * @param historicalChance how often a fall that far actually happened, 0 to 100, or null
     * @param windows          how many stretches of the record the historical figure counts
     * @param atrMultiple      the stop's distance in units of the share's average daily range
     * @param dailyMovePercent how much the share typically moves in a day, one standard deviation
     * @param tailsMatter      true when the record says it happens more often than the model allows
     */
    public record Stop(
            Long orderId,
            String symbol,
            String name,
            BigDecimal price,
            BigDecimal stopPrice,
            BigDecimal awayPercent,
            BigDecimal atrMultiple,
            BigDecimal dailyMovePercent,
            BigDecimal modelChance,
            BigDecimal historicalChance,
            int windows,
            boolean insideTheNoise,
            boolean tailsMatter,
            String verdict
    ) {
    }
}
