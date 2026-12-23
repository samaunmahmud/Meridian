package com.meridian.backend.service;

import com.meridian.backend.exception.InvalidRequestException;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Where to get out of a position: sell at takeProfit or better, or once the price falls to stopLoss. */
record Exits(BigDecimal takeProfit, BigDecimal stopLoss) {
    static final Exits NONE = new Exits(null, null);

    boolean any() {
        return takeProfit != null || stopLoss != null;
    }

    /** Refuses exits that would trigger straight away at {@code price}. */
    void requireAround(BigDecimal price) {
        if (takeProfit != null && takeProfit.signum() <= 0 || stopLoss != null && stopLoss.signum() <= 0) {
            throw new InvalidRequestException("Take-profit and stop-loss prices must be greater than zero");
        }
        if (price == null) return; // the order's own check reports the missing price
        if (takeProfit != null && takeProfit.compareTo(price) <= 0) {
            throw new InvalidRequestException("The take-profit must be above " + plain(price));
        }
        if (stopLoss != null && stopLoss.compareTo(price) >= 0) {
            throw new InvalidRequestException("The stop-loss must be below " + plain(price));
        }
    }

    private static String plain(BigDecimal price) {
        return price.setScale(Math.max(2, price.stripTrailingZeros().scale()), RoundingMode.HALF_UP).toPlainString();
    }
}
