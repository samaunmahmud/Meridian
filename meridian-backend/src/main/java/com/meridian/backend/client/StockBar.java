package com.meridian.backend.client;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * A stock's trading day as the provider reports it alongside the price: the day's range, its last
 * price, and its volume where the provider has one.
 *
 * @param tradingDay the day the figures belong to, as the provider dates it
 * @param volume     shares traded, or null when the provider reports none (Finnhub's quote does not)
 */
public record StockBar(LocalDate tradingDay, BigDecimal high, BigDecimal low, BigDecimal close, Long volume) {

    /** A range is only usable if it is a range: a positive low and a high that is not below it. */
    public boolean usable() {
        return tradingDay != null && high != null && low != null && close != null
                && low.signum() > 0 && high.compareTo(low) >= 0 && close.signum() > 0;
    }
}
