package com.meridian.backend.dto;

import com.meridian.backend.service.lab.Rule;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * A search to run in the strategy lab. The prices come from exactly one of three places.
 *
 * @param symbol   a tracked ticker, using the daily bars Meridian has recorded for it
 * @param prices   the user's own history, oldest first
 * @param seed     a made-up market with no pattern in it, the same one every time for the same number
 * @param families the ideas to try; every setting of each is tried
 * @param costBps  what one buy or sell costs, in hundredths of a percent; null means Meridian's commission
 * @param searches how many different searches of these same prices this makes, counting this one. Trying
 *                 again until something passes is the same mistake as trying many rules, so each one
 *                 raises the bar
 */
public record LabRequest(String symbol, List<Close> prices, Integer seed, Set<Rule.Family> families,
                         BigDecimal costBps, Integer searches) {

    public record Close(LocalDate date, BigDecimal close) {
    }
}
