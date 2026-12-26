package com.meridian.backend.service;

import com.meridian.backend.exception.InvalidRequestException;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** How money and shares are rounded. The database keeps four decimal places, so nothing may move in finer steps. */
final class Amounts {

    static final int DECIMALS = 4;

    private Amounts() {
    }

    /**
     * Price times quantity, rounded once. The balance and the history must both use this figure: rounding them
     * separately when they are saved can leave them 0.0001 apart, a little more with every trade.
     */
    static BigDecimal valueOf(BigDecimal price, BigDecimal quantity) {
        return price.multiply(quantity).setScale(DECIMALS, RoundingMode.HALF_UP);
    }

    /** Refuses an amount that would be changed by saving it. */
    static void requireStorable(BigDecimal amount, String what) {
        if (amount != null && amount.stripTrailingZeros().scale() > DECIMALS) {
            throw new InvalidRequestException(what + " can have at most " + DECIMALS + " decimal places");
        }
    }
}
