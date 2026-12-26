package com.meridian.backend.service;

import com.meridian.backend.dto.OrderResponse;
import com.meridian.backend.model.Order;

import java.math.BigDecimal;

/** Turns an order into what the API sends. */
final class OrderResponses {

    private OrderResponses() {
    }

    static OrderResponse of(Order order, BigDecimal realizedPnL) {
        return new OrderResponse(
                order.getId(), order.getTicker().getSymbol(), order.getType(), order.getKind(), order.getStatus(),
                order.getQuantity(), order.getLimitPrice(), order.getStopPrice(), order.getPrice(), order.getFeeAmount(),
                order.getCreatedAt(), order.getExecutedAt(), realizedPnL, order.getRejectionReason(),
                order.getSettlementCurrency(), order.getSettlementAmount(), order.getTrailPercent(), order.getNote(),
                order.getLinkedOrderId(), order.getTakeProfitPrice(), order.getStopLossPrice(),
                order.getReferencePrice(), order.getSpreadCost(), order.getImpactCost()
        );
    }
}
