package com.meridian.backend.service;

import com.meridian.backend.dto.BooksCheckResponse;
import com.meridian.backend.dto.BooksCheckResponse.Difference;
import com.meridian.backend.model.Holding;
import com.meridian.backend.model.Order;
import com.meridian.backend.model.OrderStatus;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.model.Portfolio;
import com.meridian.backend.model.SupportedCurrency;
import com.meridian.backend.model.User;
import com.meridian.backend.model.Wallet;
import com.meridian.backend.repository.HoldingRepository;
import com.meridian.backend.repository.OrderRepository;
import com.meridian.backend.repository.PortfolioRepository;
import com.meridian.backend.repository.TransactionRepository;
import com.meridian.backend.repository.WalletRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Works out every balance again from its history and compares it with what is stored.
 *
 * Balances are kept as plain numbers so they are quick to read, which means a bug could change one without leaving a
 * trace. The history says where each number came from, so a difference shows that something went wrong, and where.
 * It only reports: putting a balance right is a decision for a person.
 */
@Service
public class BooksCheck {

    private static final Logger log = LoggerFactory.getLogger(BooksCheck.class);

    // Trades made before amounts were rounded once (see Amounts) can be a few 0.0001s apart.
    private static final BigDecimal MONEY_TOLERANCE = new BigDecimal("0.01");

    private final PortfolioAccess access;
    private final PortfolioRepository portfolios;
    private final WalletRepository wallets;
    private final HoldingRepository holdings;
    private final OrderRepository orders;
    private final TransactionRepository transactions;
    private final Clock clock;
    private final TransactionTemplate perPortfolio;

    public BooksCheck(PortfolioAccess access, PortfolioRepository portfolios, WalletRepository wallets,
                      HoldingRepository holdings, OrderRepository orders, TransactionRepository transactions,
                      Clock clock, PlatformTransactionManager transactionManager) {
        this.access = access;
        this.portfolios = portfolios;
        this.wallets = wallets;
        this.holdings = holdings;
        this.orders = orders;
        this.transactions = transactions;
        this.clock = clock;
        this.perPortfolio = new TransactionTemplate(transactionManager);
    }

    @Transactional
    public BooksCheckResponse check(User user) {
        return check(access.lock(user));
    }

    /** Checks everyone, one short transaction each. Returns how many portfolios don't add up. */
    public int checkAll() {
        int wrong = 0;
        for (Long id : portfolios.findAllIds()) {
            try {
                BooksCheckResponse result = perPortfolio.execute(tx -> portfolios.findByIdForUpdate(id).map(this::check).orElse(null));
                if (result == null || result.balanced()) continue; // null: the account was deleted meanwhile
                wrong++;
                log.error("Portfolio {} does not match its history: {}", id, result.differences());
            } catch (RuntimeException e) {
                log.warn("Could not check portfolio {}", id, e);
            }
        }
        return wrong;
    }

    // The caller holds the portfolio lock, so no trade can happen between reading the balances and the history.
    private BooksCheckResponse check(Portfolio portfolio) {
        Map<String, BigDecimal> recorded = new TreeMap<>();
        Map<String, BigDecimal> expected = new TreeMap<>();
        long entries = 0;

        recorded.put(money("USD"), portfolio.getCashBalance());
        recorded.put(held(money("USD")), portfolio.getReservedCash());
        for (Wallet wallet : wallets.findByPortfolioId(portfolio.getId())) {
            recorded.put(money(wallet.getCurrency().name()), wallet.getBalance());
            recorded.put(held(money(wallet.getCurrency().name())), wallet.getReservedBalance());
        }
        for (Holding holding : holdings.findByPortfolioId(portfolio.getId())) {
            String shares = shares(holding.getTicker().getSymbol());
            recorded.put(shares, holding.getQuantity());
            recorded.put(held(shares), holding.getReservedQuantity());
        }

        expected.put(money("USD"), PortfolioAccess.STARTING_CASH);
        for (TransactionRepository.CurrencyTotal total : transactions.totalsByCurrency(portfolio.getId())) {
            // the first deposits and withdrawals have no currency stored: they were all in USD
            expected.merge(money(total.getCurrency() == null ? "USD" : total.getCurrency()), total.getAmount(), BigDecimal::add);
            entries += total.getEntries();
        }
        for (OrderRepository.ShareTotal total : orders.filledShares(portfolio.getId())) {
            BigDecimal quantity = total.getType() == OrderType.BUY ? total.getQuantity() : total.getQuantity().negate();
            expected.merge(shares(total.getSymbol()), quantity, BigDecimal::add);
            entries += total.getEntries();
        }
        for (Order order : orders.findByPortfolioIdAndStatusOrderByCreatedAtDesc(portfolio.getId(), OrderStatus.PENDING)) {
            if (order.getType() == OrderType.BUY) {
                SupportedCurrency currency = TradeExecutor.settlementOf(order);
                expected.merge(held(money(currency.name())), OrderReservations.heldBy(order), BigDecimal::add);
            } else if (order.getLinkedOrderId() == null || order.getId() < order.getLinkedOrderId()) {
                // a take-profit and its stop-loss hold the same shares, once
                expected.merge(held(shares(order.getTicker().getSymbol())), order.getQuantity(), BigDecimal::add);
            }
        }

        TreeSet<String> items = new TreeSet<>(recorded.keySet());
        items.addAll(expected.keySet());
        List<Difference> differences = new ArrayList<>();
        for (String item : items) {
            BigDecimal is = recorded.getOrDefault(item, BigDecimal.ZERO);
            BigDecimal shouldBe = expected.getOrDefault(item, BigDecimal.ZERO);
            BigDecimal allowed = item.contains(" shares") ? BigDecimal.ZERO : MONEY_TOLERANCE;
            if (is.subtract(shouldBe).abs().compareTo(allowed) > 0) differences.add(new Difference(item, is, shouldBe));
        }
        return new BooksCheckResponse(differences.isEmpty(), entries, differences, clock.instant());
    }

    private static String money(String currency) {
        return currency + " balance";
    }

    private static String shares(String symbol) {
        return symbol + " shares";
    }

    private static String held(String item) {
        return item + " held for orders";
    }
}
