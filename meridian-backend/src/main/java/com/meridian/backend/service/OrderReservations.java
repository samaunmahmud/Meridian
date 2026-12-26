package com.meridian.backend.service;

import com.meridian.backend.exception.InsufficientFundsException;
import com.meridian.backend.exception.InsufficientSharesException;
import com.meridian.backend.model.Holding;
import com.meridian.backend.model.Order;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.model.Portfolio;
import com.meridian.backend.model.SupportedCurrency;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.repository.HoldingRepository;
import com.meridian.backend.repository.PortfolioRepository;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Money and shares held for orders that have not filled yet, so they can't be promised to two orders at once.
 * Whatever is held here must be released exactly once: when the order fills, is cancelled or is rejected.
 */
@Component
class OrderReservations {

    private final PortfolioRepository portfolioRepository;
    private final HoldingRepository holdingRepository;
    private final FeeService feeService;
    private final WalletService walletService;
    private final TradeExecutor executor;

    OrderReservations(PortfolioRepository portfolioRepository,
                      HoldingRepository holdingRepository,
                      FeeService feeService,
                      WalletService walletService,
                      TradeExecutor executor) {
        this.portfolioRepository = portfolioRepository;
        this.holdingRepository = holdingRepository;
        this.feeService = feeService;
        this.walletService = walletService;
        this.executor = executor;
    }

    /**
     * Holds the most that buying at {@code price} can cost, commission included, in the settlement wallet.
     * Returns the amount held, in that wallet's currency.
     */
    BigDecimal holdCash(Portfolio portfolio, BigDecimal price, BigDecimal quantity, SupportedCurrency settlement) {
        BigDecimal notional = Amounts.valueOf(price, quantity); // as the fill will work it out
        BigDecimal totalUsd = notional.add(feeService.commissionFor(notional));
        if (settlement == SupportedCurrency.USD) {
            BigDecimal reservedAmount = totalUsd;
            if (portfolio.getAvailableCash().compareTo(reservedAmount) < 0) {
                throw new InsufficientFundsException(
                        "Insufficient funds: need " + reservedAmount + " (including fees) but only "
                                + portfolio.getAvailableCash() + " available");
            }
            portfolio.setReservedCash(portfolio.getReservedCash().add(reservedAmount));
            portfolioRepository.save(portfolio);
            return reservedAmount;
        } else {
            // Rounded up, exactly as the fill will round it.
            BigDecimal reservedAmount = totalUsd.divide(executor.usdPerUnit(settlement), 4, RoundingMode.UP);
            walletService.reserve(portfolio, settlement, reservedAmount);
            return reservedAmount;
        }
    }

    void holdShares(Portfolio portfolio, Ticker ticker, BigDecimal quantity, SupportedCurrency settlement) {
        // Nothing to reserve in cash, but fail now (not at fill time) if
        // the wallet's exchange rate isn't known.
        if (settlement != SupportedCurrency.USD) {
            executor.usdPerUnit(settlement);
        }
        Holding holding = holdingRepository.findByPortfolioIdAndTickerId(portfolio.getId(), ticker.getId())
                .orElseThrow(() -> new InsufficientSharesException(
                        "You don't own any shares of " + ticker.getSymbol()));
        if (holding.getAvailableQuantity().compareTo(quantity) < 0) {
            throw new InsufficientSharesException(
                    "Insufficient shares: trying to sell " + quantity + " but only "
                            + holding.getAvailableQuantity() + " available (rest reserved by other open orders)");
        }
        holding.setReservedQuantity(holding.getReservedQuantity().add(quantity));
        holdingRepository.save(holding);
    }

    /** Money a waiting buy holds, in its settlement currency. */
    static BigDecimal heldBy(Order order) {
        // Orders placed before reservedAmount existed only held price * quantity.
        return order.getReservedAmount() != null
                ? order.getReservedAmount()
                : order.getLimitPrice().multiply(order.getQuantity());
    }

    void release(Order order) {
        Portfolio portfolio = order.getPortfolio();
        if (order.getType() == OrderType.BUY) {
            SupportedCurrency currency = TradeExecutor.settlementOf(order);
            if (currency == SupportedCurrency.USD) {
                portfolio.setReservedCash(portfolio.getReservedCash().subtract(heldBy(order)).max(BigDecimal.ZERO));
                portfolioRepository.save(portfolio);
            } else {
                walletService.release(portfolio, currency, order.getReservedAmount());
            }
        } else {
            holdingRepository.findByPortfolioIdAndTickerId(portfolio.getId(), order.getTicker().getId())
                    .ifPresent(holding -> {
                        holding.setReservedQuantity(holding.getReservedQuantity().subtract(order.getQuantity()));
                        holdingRepository.save(holding);
                    });
        }
    }
}
