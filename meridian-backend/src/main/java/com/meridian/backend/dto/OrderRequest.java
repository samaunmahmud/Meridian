package com.meridian.backend.dto;

import com.meridian.backend.model.OrderKind;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.model.SupportedCurrency;

import java.math.BigDecimal;

public record OrderRequest(
        String symbol,
        OrderType type,
        OrderKind kind,
        BigDecimal quantity,
        BigDecimal limitPrice,
        BigDecimal stopPrice,
        // Wallet to pay from (buy) or be paid into (sell). Null = USD.
        // A limit buy reserves the money in this wallet until it fills or is cancelled.
        SupportedCurrency settlementCurrency,
        // TRAILING_STOP only: the stop follows the highest price this many percent below it.
        BigDecimal trailPercent,
        // Exits. On a buy: sell the shares at either price once they are bought. On a LIMIT sell (its limit is the
        // take-profit) a stopLossPrice, or on a STOP_LOSS sell a takeProfitPrice, adds the other half of the pair:
        // whichever fills first cancels the other. Null = none.
        BigDecimal takeProfitPrice,
        BigDecimal stopLossPrice
) {
    // Convenience for the common USD case.
    public OrderRequest(String symbol, OrderType type, OrderKind kind, BigDecimal quantity,
                        BigDecimal limitPrice, BigDecimal stopPrice) {
        this(symbol, type, kind, quantity, limitPrice, stopPrice, null, null, null, null);
    }

    public OrderRequest(String symbol, OrderType type, OrderKind kind, BigDecimal quantity,
                        BigDecimal limitPrice, BigDecimal stopPrice, SupportedCurrency settlementCurrency) {
        this(symbol, type, kind, quantity, limitPrice, stopPrice, settlementCurrency, null, null, null);
    }

    public OrderRequest(String symbol, OrderType type, OrderKind kind, BigDecimal quantity, BigDecimal limitPrice,
                        BigDecimal stopPrice, SupportedCurrency settlementCurrency, BigDecimal trailPercent) {
        this(symbol, type, kind, quantity, limitPrice, stopPrice, settlementCurrency, trailPercent, null, null);
    }
}
