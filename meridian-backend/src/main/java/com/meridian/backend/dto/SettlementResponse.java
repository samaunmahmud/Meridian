package com.meridian.backend.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * What the account's cash is really worth today, once settlement is taken into account.
 *
 * @param asOf             the day the account was read on
 * @param currencies       the settled and unsettled split, one entry per currency the account holds
 * @param pending          money from sales that has not arrived yet, earliest first
 * @param violations       good faith violations in the trade history, most recent first
 * @param violationsInYear how many of them fall inside the rolling twelve months
 * @param restrictedUntil  the day a settled-cash restriction would lift, or null when there is none
 */
public record SettlementResponse(LocalDate asOf, List<CurrencyCash> currencies, List<PendingSettlement> pending,
                                 List<GoodFaithViolation> violations, int violationsInYear,
                                 LocalDate restrictedUntil) {

    /**
     * @param settled   cash whose settlement date has passed: spendable with no strings
     * @param unsettled proceeds of sales that have not reached their settlement date
     * @param total     the two together, which is the balance Meridian actually holds
     */
    public record CurrencyCash(String currency, BigDecimal settled, BigDecimal unsettled, BigDecimal total) {
    }

    /** @param daysAway settlement days from asOf, so 0 means it lands today */
    public record PendingSettlement(Long orderId, String symbol, BigDecimal amount, String currency,
                                    LocalDate tradeDate, LocalDate settlementDate, long daysAway) {
    }

    /**
     * @param fundsSettleOn when the money behind the opening trade arrived: selling on or after this would
     *                      have been fine
     * @param unsettledUsed how much of the opening trade was paid for with money still on its way
     */
    public record GoodFaithViolation(Long sellOrderId, Long buyOrderId, String symbol, String currency,
                                     LocalDate tradeDate, LocalDate fundsSettleOn, BigDecimal unsettledUsed,
                                     boolean withinYear) {
    }
}
