package com.meridian.backend.dto;

import com.meridian.backend.model.OrderKind;
import com.meridian.backend.model.OrderStatus;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.model.SupportedCurrency;
import java.math.BigDecimal;
import java.time.Instant;

public record OrderResponse(
        Long id,
        String symbol,
        OrderType type,
        OrderKind kind,
        OrderStatus status,
        BigDecimal quantity,
        BigDecimal limitPrice,
        BigDecimal stopPrice,
        BigDecimal price,
        BigDecimal feeAmount,
        Instant createdAt,
        Instant executedAt,
        BigDecimal realizedPnL,
        String rejectionReason,
        SupportedCurrency settlementCurrency,   // wallet used, or null for USD
        BigDecimal settlementAmount,            // amount paid / received in that currency
        BigDecimal trailPercent,                // TRAILING_STOP only; stopPrice is its current stop
        String note,                            // the user's own note, or null
        Long linkedOrderId,                     // the other half of a take-profit / stop-loss pair, or null
        BigDecimal takeProfitPrice,             // a buy's exits, placed when it fills; null = none
        BigDecimal stopLossPrice,
        BigDecimal referencePrice,              // the price on the screen when a market order was placed
        BigDecimal spreadCost,                  // per share: half the spread it crossed
        BigDecimal impactCost                   // per share: the impact of its own size
) {
}
