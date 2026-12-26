package com.meridian.backend.dto;

import com.meridian.backend.model.OrderType;

import java.math.BigDecimal;

/**
 * What a market order of this size is expected to cost beyond the price on the screen, before it is
 * placed.
 *
 * @param referencePrice  the last traded price
 * @param estimatedFill   what the order is expected to fill at
 * @param spreadCost      per share, from crossing half the spread
 * @param impactCost      per share, from the size of the order against the day's volume
 * @param totalCost       per share, the two added up
 * @param totalForOrder   the whole order's cost against filling at the reference price
 * @param totalBps        the cost as basis points of the price
 * @param basis           in plain words, which inputs the estimate had and which it lacked
 * @param daysOfHistory   trading days the estimate was made from
 * @param dayVolume       shares traded on the most recent day the feed reported, or null
 */
public record ExecutionEstimateResponse(
        String symbol,
        OrderType side,
        BigDecimal quantity,
        BigDecimal referencePrice,
        BigDecimal estimatedFill,
        BigDecimal spreadCost,
        BigDecimal impactCost,
        BigDecimal totalCost,
        BigDecimal totalForOrder,
        BigDecimal totalBps,
        String basis,
        int daysOfHistory,
        Long dayVolume
) {
}
