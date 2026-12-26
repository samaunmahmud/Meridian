package com.meridian.backend.service;

import com.meridian.backend.dto.HoldingResponse;
import com.meridian.backend.dto.PortfolioResponse;
import com.meridian.backend.dto.PortfolioSnapshotResponse;
import com.meridian.backend.dto.TransactionResponse;
import com.meridian.backend.exception.InsufficientFundsException;
import com.meridian.backend.exception.InvalidRequestException;
import com.meridian.backend.model.Holding;
import com.meridian.backend.model.Portfolio;
import com.meridian.backend.model.PortfolioSnapshot;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.model.Transaction;
import com.meridian.backend.model.TransactionType;
import com.meridian.backend.model.User;
import com.meridian.backend.repository.HoldingRepository;
import com.meridian.backend.repository.PortfolioRepository;
import com.meridian.backend.repository.PortfolioSnapshotRepository;
import com.meridian.backend.repository.TransactionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** The portfolio itself: what it is worth, how that changed, and money added or taken out. Orders are in OrderService. */
@Service
public class PortfolioService {

    // Real historical total-value points, oldest first — exactly what the
    // frontend needs to draw a genuine equity curve.
    public static final int DEFAULT_HISTORY_POINTS = 500;

    private final PortfolioAccess portfolios;
    private final PortfolioRepository portfolioRepository;
    private final HoldingRepository holdingRepository;
    private final PortfolioSnapshotRepository portfolioSnapshotRepository;
    private final TransactionRepository transactionRepository;
    private final TradePrices prices;

    public PortfolioService(PortfolioAccess portfolios,
                            PortfolioRepository portfolioRepository,
                            HoldingRepository holdingRepository,
                            PortfolioSnapshotRepository portfolioSnapshotRepository,
                            TransactionRepository transactionRepository,
                            TradePrices prices) {
        this.portfolios = portfolios;
        this.portfolioRepository = portfolioRepository;
        this.holdingRepository = holdingRepository;
        this.portfolioSnapshotRepository = portfolioSnapshotRepository;
        this.transactionRepository = transactionRepository;
        this.prices = prices;
    }

    // Reads lazy relations (each holding's ticker), so it needs a database session. A web
    // request has one for its whole duration, but the snapshot scheduler runs on a thread
    // that does not, and this used to throw LazyInitializationException every minute for
    // anyone who held a stock, so their equity curve was never recorded.
    // (Not readOnly: PortfolioAccess can insert a missing portfolio for an old account.)
    @Transactional
    public PortfolioResponse getPortfolioValuation(User user) {
        Portfolio portfolio = portfolios.getOrCreate(user);
        List<Holding> holdings = holdingRepository.findByPortfolioId(portfolio.getId());

        List<HoldingResponse> holdingResponses = holdings.stream()
                .map(this::toHoldingResponse)
                .toList();

        BigDecimal holdingsValue = holdingResponses.stream()
                .map(HoldingResponse::marketValue)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        BigDecimal totalValue = portfolio.getCashBalance().add(holdingsValue);

        return new PortfolioResponse(
                portfolio.getCashBalance(), portfolio.getReservedCash(), portfolio.getAvailableCash(),
                holdingsValue, totalValue, holdingResponses, null
        );
    }

    private HoldingResponse toHoldingResponse(Holding holding) {
        Ticker ticker = holding.getTicker();
        BigDecimal currentPrice = prices.current(ticker);
        BigDecimal marketValue = currentPrice.multiply(holding.getQuantity());
        BigDecimal costBasis = holding.getAvgCost().multiply(holding.getQuantity());
        BigDecimal gainLoss = marketValue.subtract(costBasis);
        BigDecimal gainLossPct = costBasis.compareTo(BigDecimal.ZERO) == 0
                ? BigDecimal.ZERO
                : gainLoss.divide(costBasis, 4, RoundingMode.HALF_UP).multiply(new BigDecimal("100"));

        return new HoldingResponse(
                ticker.getSymbol(), ticker.getName(), holding.getQuantity(), holding.getReservedQuantity(),
                holding.getAvailableQuantity(), holding.getAvgCost(), currentPrice, marketValue, gainLoss, gainLossPct
        );
    }

    public List<PortfolioSnapshotResponse> getPortfolioHistory(User user) {
        return getPortfolioHistory(user, null);
    }

    /** Oldest first, at most {@code points} snapshots (default 500) spread evenly over the whole history. */
    public List<PortfolioSnapshotResponse> getPortfolioHistory(User user, Integer points) {
        return getPortfolioHistory(user, points, null);
    }

    /**
     * Oldest first, at most {@code points} snapshots (default 500) spread evenly over {@code range}
     * ("1D", "1W", "1M", "3M", "1Y" or "ALL"; null is all of it).
     */
    public List<PortfolioSnapshotResponse> getPortfolioHistory(User user, Integer points, String range) {
        int max = points == null ? DEFAULT_HISTORY_POINTS : points;
        if (max < 2 || max > 5000) {
            throw new InvalidRequestException("points must be between 2 and 5000");
        }
        Duration window = MarketDataService.windowFor(range);
        Portfolio portfolio = portfolios.getOrCreate(user);
        List<PortfolioSnapshot> snapshots = window == null
                ? portfolioSnapshotRepository.findByPortfolioIdOrderByRecordedAtAsc(portfolio.getId())
                : portfolioSnapshotRepository.findByPortfolioIdAndRecordedAtGreaterThanEqualOrderByRecordedAtAsc(
                        portfolio.getId(), Instant.now().minus(window));
        return Downsample.evenlyOverTime(snapshots, max, PortfolioSnapshot::getRecordedAt).stream()
                .map(s -> new PortfolioSnapshotResponse(s.getTotalValue(), s.getRecordedAt()))
                .toList();
    }

    @Transactional
    public TransactionResponse deposit(BigDecimal amount, User user) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidRequestException("Deposit amount must be greater than zero");
        }
        Amounts.requireStorable(amount, "A deposit");

        Portfolio portfolio = portfolios.lock(user);
        portfolio.setCashBalance(portfolio.getCashBalance().add(amount));
        portfolioRepository.save(portfolio);

        Transaction transaction = transactionRepository.save(
                new Transaction(portfolio, TransactionType.DEPOSIT, amount, portfolio.getCashBalance(),
                        "USD", "Deposit", null));
        return toTransactionResponse(transaction);
    }

    @Transactional
    public TransactionResponse withdraw(BigDecimal amount, User user) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidRequestException("Withdrawal amount must be greater than zero");
        }
        Amounts.requireStorable(amount, "A withdrawal");

        Portfolio portfolio = portfolios.lock(user);
        if (portfolio.getAvailableCash().compareTo(amount) < 0) {
            throw new InsufficientFundsException(
                    "Insufficient available funds: need " + amount + " but only "
                            + portfolio.getAvailableCash() + " available (rest reserved by open orders)");
        }

        portfolio.setCashBalance(portfolio.getCashBalance().subtract(amount));
        portfolioRepository.save(portfolio);

        Transaction transaction = transactionRepository.save(
                new Transaction(portfolio, TransactionType.WITHDRAWAL, amount.negate(), portfolio.getCashBalance(),
                        "USD", "Withdrawal", null));
        return toTransactionResponse(transaction);
    }

    public List<TransactionResponse> getTransactionHistory(User user) {
        Portfolio portfolio = portfolios.getOrCreate(user);
        return transactionRepository.findByPortfolioIdOrderByCreatedAtDesc(portfolio.getId()).stream()
                .map(this::toTransactionResponse)
                .toList();
    }

    private TransactionResponse toTransactionResponse(Transaction transaction) {
        return new TransactionResponse(
                transaction.getId(), transaction.getType(), transaction.getAmount(),
                transaction.getBalanceAfter(), transaction.getCurrency(), transaction.getDescription(),
                transaction.getRelatedOrderId(), transaction.getCreatedAt()
        );
    }
}
