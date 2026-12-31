package com.meridian.backend.service;

import com.meridian.backend.exception.InsufficientFundsException;
import com.meridian.backend.exception.InsufficientSharesException;
import com.meridian.backend.exception.InvalidRequestException;
import com.meridian.backend.model.Holding;
import com.meridian.backend.model.Order;
import com.meridian.backend.model.Portfolio;
import com.meridian.backend.model.SupportedCurrency;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.model.Transaction;
import com.meridian.backend.model.TransactionType;
import com.meridian.backend.repository.HoldingRepository;
import com.meridian.backend.repository.PortfolioRepository;
import com.meridian.backend.repository.TransactionRepository;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Moves the money and the shares of one trade at a given price, and writes it to the transaction history.
 * It decides nothing: whether and when to trade is up to OrderPlacement and PendingOrderFiller. The caller holds the
 * portfolio lock and the transaction.
 */
@Component
class TradeExecutor {

    private final PortfolioRepository portfolioRepository;
    private final HoldingRepository holdingRepository;
    private final TransactionRepository transactionRepository;
    private final FeeService feeService;
    private final WalletService walletService;
    private final FxRateService fxRateService;

    TradeExecutor(PortfolioRepository portfolioRepository,
                  HoldingRepository holdingRepository,
                  TransactionRepository transactionRepository,
                  FeeService feeService,
                  WalletService walletService,
                  FxRateService fxRateService) {
        this.portfolioRepository = portfolioRepository;
        this.holdingRepository = holdingRepository;
        this.transactionRepository = transactionRepository;
        this.feeService = feeService;
        this.walletService = walletService;
        this.fxRateService = fxRateService;
    }

    // What the order should remember about its fill. realizedPnL is null for a buy, usdPerGbp when no recent rate is known.
    record TradeExecution(BigDecimal realizedPnL, BigDecimal fee, BigDecimal settlementAmount, BigDecimal usdPerGbp) {
    }

    // USD trades settle from the portfolio's cash, checked against availableCash
    // (not raw cashBalance) so a MARKET buy can never spend money already
    // earmarked by someone else's pending LIMIT buy — and, on the pending-fill
    // path, this order's own reservation was already released just before this
    // call runs.
    //
    // A non-USD `settlement` pays from that currency's wallet instead. The USD
    // total is converted at the live rate minus the same 0.5% spread as a
    // manual conversion, so trading straight from a EUR wallet costs exactly
    // what converting first and then buying would. The amount charged is
    // rounded up, never down, so the spread can't be rounded away.
    TradeExecution buy(Portfolio portfolio, Ticker ticker, BigDecimal quantity, BigDecimal price,
                       Long orderId, SupportedCurrency settlement) {
        BigDecimal cost = Amounts.valueOf(price, quantity);
        BigDecimal fee = feeService.commissionFor(cost);
        BigDecimal totalDebit = cost.add(fee);
        BigDecimal settled;

        if (settlement == SupportedCurrency.USD) {
            if (portfolio.getAvailableCash().compareTo(totalDebit) < 0) {
                throw new InsufficientFundsException(
                        "Insufficient funds: need " + totalDebit + " (including fees) but only "
                                + portfolio.getAvailableCash() + " available");
            }

            BigDecimal afterCost = portfolio.getCashBalance().subtract(cost);
            BigDecimal afterFee = afterCost.subtract(fee);
            portfolio.setCashBalance(afterFee);
            portfolioRepository.save(portfolio);

            transactionRepository.save(new Transaction(portfolio, TransactionType.BUY, cost.negate(), afterCost,
                    "USD", "Bought " + quantity + " " + ticker.getSymbol(), orderId));
            transactionRepository.save(new Transaction(portfolio, TransactionType.FEE, fee.negate(), afterFee,
                    "USD", "Commission on " + ticker.getSymbol() + " order", orderId));
            settled = totalDebit;
        } else {
            BigDecimal usdPerUnit = usdPerUnit(settlement);
            BigDecimal totalPaid = totalDebit.divide(usdPerUnit, 4, RoundingMode.UP);
            BigDecimal feePaid = fee.divide(usdPerUnit, 4, RoundingMode.HALF_UP);
            BigDecimal costPaid = totalPaid.subtract(feePaid);

            BigDecimal afterFee = walletService.debitWallet(portfolio, settlement, totalPaid);
            BigDecimal afterCost = afterFee.add(feePaid);

            String via = " (paid from " + settlement + " wallet)";
            transactionRepository.save(new Transaction(portfolio, TransactionType.BUY, costPaid.negate(), afterCost,
                    settlement.name(), "Bought " + quantity + " " + ticker.getSymbol() + via, orderId));
            transactionRepository.save(new Transaction(portfolio, TransactionType.FEE, feePaid.negate(), afterFee,
                    settlement.name(), "Commission on " + ticker.getSymbol() + " order", orderId));
            settled = totalPaid;
        }

        Holding holding = holdingRepository.findByPortfolioIdAndTickerId(portfolio.getId(), ticker.getId())
                .orElse(null);

        if (holding == null) {
            holdingRepository.save(new Holding(portfolio, ticker, quantity, price));
        } else {
            BigDecimal existingCostBasis = holding.getAvgCost().multiply(holding.getQuantity());
            BigDecimal newCostBasis = existingCostBasis.add(price.multiply(quantity));
            BigDecimal newQuantity = holding.getQuantity().add(quantity);
            BigDecimal newAvgCost = newCostBasis.divide(newQuantity, 4, RoundingMode.HALF_UP);

            holding.setQuantity(newQuantity);
            holding.setAvgCost(newAvgCost);
            holdingRepository.save(holding);
        }

        return new TradeExecution(null, fee, settled, fxRateService.recentUsdPerGbp()); // buys never realize a gain/loss
    }

    // Checked against availableQuantity (not raw quantity) so a MARKET sell
    // can never sell shares already earmarked by someone else's pending
    // LIMIT/STOP_LOSS sell order — and, on the pending-fill path, this
    // order's own reservation was already released just before this call runs.
    //
    // With a non-USD `settlement` the proceeds (after commission) are
    // converted at the live rate minus the 0.5% spread and credited to that
    // wallet, rounded down.
    TradeExecution sell(Portfolio portfolio, Ticker ticker, BigDecimal quantity, BigDecimal price,
                        Long orderId, SupportedCurrency settlement) {
        Holding holding = holdingRepository.findByPortfolioIdAndTickerId(portfolio.getId(), ticker.getId())
                .orElseThrow(() -> new InsufficientSharesException(
                        "You don't own any shares of " + ticker.getSymbol()));

        if (holding.getAvailableQuantity().compareTo(quantity) < 0) {
            throw new InsufficientSharesException(
                    "Insufficient shares: trying to sell " + quantity + " but only "
                            + holding.getAvailableQuantity() + " available (rest reserved by other open orders)");
        }

        BigDecimal realizedPnL = price.subtract(holding.getAvgCost()).multiply(quantity);

        BigDecimal proceeds = Amounts.valueOf(price, quantity);
        BigDecimal fee = feeService.commissionFor(proceeds);
        BigDecimal settled;

        // Commission has a floor, so a small enough sale raises less than it costs and the cash balance goes DOWN on
        // a sale. The non-USD branch below has always refused that, because a negative amount cannot be credited to a
        // wallet; the USD branch did it quietly, which made the advice in that refusal ("sell it into your USD
        // balance instead") point at the one path that loses you money without saying so.
        //
        // Refused here too now, with one exception: closing the position outright. Otherwise a leftover worth less
        // than the commission could never be sold at all, and being stuck with it is worse than paying to be rid of
        // it. That is a choice the seller makes by selling the lot, not a surprise on the way past.
        boolean closesThePosition = holding.getQuantity().compareTo(quantity) == 0;
        if (settlement == SupportedCurrency.USD && fee.compareTo(proceeds) >= 0 && !closesThePosition) {
            throw new InvalidRequestException(
                    "Selling " + quantity.stripTrailingZeros().toPlainString() + " " + ticker.getSymbol()
                            + " raises $" + proceeds.setScale(2, RoundingMode.HALF_UP).toPlainString()
                            + " and the commission on it is $" + fee.setScale(2, RoundingMode.HALF_UP).toPlainString()
                            + ", so the sale would cost you more than it pays. Sell more of it, or sell the whole "
                            + "holding to close it.");
        }

        if (settlement == SupportedCurrency.USD) {
            BigDecimal afterProceeds = portfolio.getCashBalance().add(proceeds);
            BigDecimal afterFee = afterProceeds.subtract(fee);
            portfolio.setCashBalance(afterFee);
            portfolioRepository.save(portfolio);

            transactionRepository.save(new Transaction(portfolio, TransactionType.SELL, proceeds, afterProceeds,
                    "USD", "Sold " + quantity + " " + ticker.getSymbol(), orderId));
            transactionRepository.save(new Transaction(portfolio, TransactionType.FEE, fee.negate(), afterFee,
                    "USD", "Commission on " + ticker.getSymbol() + " order", orderId));
            settled = proceeds.subtract(fee);
        } else {
            BigDecimal netUsd = proceeds.subtract(fee);
            if (netUsd.signum() <= 0) {
                throw new InvalidRequestException(
                        "This sale is worth less than its commission; sell it into your USD balance instead");
            }
            BigDecimal rawRate = fxRateService.getRate(settlement, SupportedCurrency.USD);
            BigDecimal keep = BigDecimal.ONE.subtract(FeeService.FX_SPREAD);
            BigDecimal credited = netUsd.multiply(keep).divide(rawRate, 4, RoundingMode.DOWN);
            BigDecimal feeInWallet = fee.multiply(keep).divide(rawRate, 4, RoundingMode.HALF_UP);
            BigDecimal proceedsInWallet = credited.add(feeInWallet);

            BigDecimal afterFee = walletService.creditWallet(portfolio, settlement, credited);
            BigDecimal afterProceeds = afterFee.add(feeInWallet);

            String via = " (paid into " + settlement + " wallet)";
            transactionRepository.save(new Transaction(portfolio, TransactionType.SELL, proceedsInWallet, afterProceeds,
                    settlement.name(), "Sold " + quantity + " " + ticker.getSymbol() + via, orderId));
            transactionRepository.save(new Transaction(portfolio, TransactionType.FEE, feeInWallet.negate(), afterFee,
                    settlement.name(), "Commission on " + ticker.getSymbol() + " order", orderId));
            settled = credited;
        }

        BigDecimal remainingQuantity = holding.getQuantity().subtract(quantity);
        if (remainingQuantity.compareTo(BigDecimal.ZERO) == 0) {
            holdingRepository.delete(holding);
        } else {
            holding.setQuantity(remainingQuantity);
            holdingRepository.save(holding);
        }

        return new TradeExecution(realizedPnL, fee, settled, fxRateService.recentUsdPerGbp());
    }

    // USD received for 1 unit of `currency` after the exchange spread — the
    // rate every trade paid from a non-USD wallet is converted at.
    BigDecimal usdPerUnit(SupportedCurrency currency) {
        return fxRateService.getRate(currency, SupportedCurrency.USD)
                .multiply(BigDecimal.ONE.subtract(FeeService.FX_SPREAD));
    }

    // Orders that settled in USD before settlement currencies existed have none stored.
    static SupportedCurrency settlementOf(Order order) {
        return order.getSettlementCurrency() == null ? SupportedCurrency.USD : order.getSettlementCurrency();
    }
}
