package com.meridian.backend.service;

import com.meridian.backend.dto.SettlementResponse;
import com.meridian.backend.dto.SettlementResponse.CurrencyCash;
import com.meridian.backend.dto.SettlementResponse.GoodFaithViolation;
import com.meridian.backend.dto.SettlementResponse.PendingSettlement;
import com.meridian.backend.market.MarketCalendar;
import com.meridian.backend.model.AssetType;
import com.meridian.backend.model.Order;
import com.meridian.backend.model.OrderStatus;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.model.Portfolio;
import com.meridian.backend.model.SupportedCurrency;
import com.meridian.backend.model.Transaction;
import com.meridian.backend.model.TransactionType;
import com.meridian.backend.model.User;
import com.meridian.backend.repository.OrderRepository;
import com.meridian.backend.repository.PortfolioRepository;
import com.meridian.backend.repository.TransactionRepository;
import com.meridian.backend.settlement.CashLedger;
import com.meridian.backend.settlement.SettlementRules;
import com.meridian.backend.settlement.SettlementVenue;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * Reads the account the way a cash brokerage account would: how much of its cash has actually settled, what is
 * still on its way, and where the history broke the rules on spending money that had not arrived. The arithmetic
 * is in {@link CashLedger} and {@link SettlementRules}; this class is the part that knows about the database.
 *
 * <p>Meridian still fills and pays instantly. Nothing here blocks an order or holds money back — it tells a
 * trader what the same sequence would have cost them in a real account, which is the point of a paper one.
 */
@Service
public class SettlementService {

    /** Exchanges whose trades settle on the UK and EU cycle. Anything else listed is treated as US. */
    private static final Set<String> UK_EU_EXCHANGES = Set.of(
            "LSE", "LON", "XLON", "AIM", "EURONEXT", "XPAR", "XAMS", "XBRU", "XLIS",
            "XETRA", "XETR", "FRA", "XMIL", "BME", "XMAD", "SIX", "XSWX", "OMX", "XSTO", "XCSE", "XHEL", "XOSL");

    private final PortfolioRepository portfolioRepository;
    private final OrderRepository orderRepository;
    private final TransactionRepository transactionRepository;
    private final MarketCalendar marketCalendar;
    private final Clock clock;

    public SettlementService(PortfolioRepository portfolioRepository, OrderRepository orderRepository,
                             TransactionRepository transactionRepository, MarketCalendar marketCalendar, Clock clock) {
        this.portfolioRepository = portfolioRepository;
        this.orderRepository = orderRepository;
        this.transactionRepository = transactionRepository;
        this.marketCalendar = marketCalendar;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public SettlementResponse report(User user) {
        Portfolio portfolio = portfolioRepository.findByUserId(user.getId()).orElse(null);
        LocalDate asOf = marketCalendar.dayOf(clock.instant());
        if (portfolio == null) {
            return new SettlementResponse(asOf, List.of(), List.of(), List.of(), 0, null);
        }

        List<Order> filled = orderRepository.findByPortfolioIdAndStatusOrderByCreatedAtDesc(
                portfolio.getId(), OrderStatus.FILLED);
        List<Transaction> transactions = transactionRepository.findByPortfolioIdOrderByCreatedAtDesc(
                portfolio.getId());

        CashLedger.Report report = CashLedger.replay(
                Map.of(), fills(filled, transactions), movements(transactions), asOf);
        return toResponse(report, asOf);
    }

    /**
     * Every filled trade as a settlement fill, with the day its money changes hands worked out.
     *
     * <p>The cash comes from the BUY and SELL transaction rows rather than from the order's settlement amount,
     * because that amount folds the commission in and the commission has a row of its own: taking both would
     * charge it twice. Reading the same rows the balance was built from is also what makes the settled and
     * unsettled split add back up to the cash the account holds.
     */
    private List<CashLedger.Fill> fills(List<Order> orders, List<Transaction> transactions) {
        Map<Long, Order> byId = new LinkedHashMap<>();
        for (Order order : orders) byId.put(order.getId(), order);

        // One order can write more than one cash row; sum them before deciding anything.
        Map<Long, BigDecimal> cashByOrder = new LinkedHashMap<>();
        Map<Long, String> currencyByOrder = new LinkedHashMap<>();
        for (Transaction transaction : transactions) {
            TransactionType type = transaction.getType();
            if (type != TransactionType.BUY && type != TransactionType.SELL) continue;
            Long orderId = transaction.getRelatedOrderId();
            if (orderId == null || transaction.getAmount() == null || !byId.containsKey(orderId)) continue;
            cashByOrder.merge(orderId, transaction.getAmount().abs(), BigDecimal::add);
            currencyByOrder.putIfAbsent(orderId, transaction.getCurrency() == null
                    ? SupportedCurrency.USD.name() : transaction.getCurrency());
        }

        List<CashLedger.Fill> fills = new ArrayList<>();
        for (Map.Entry<Long, BigDecimal> entry : cashByOrder.entrySet()) {
            Order order = byId.get(entry.getKey());
            if (order.getExecutedAt() == null || order.getQuantity() == null) continue;

            SettlementVenue venue = venueOf(order);
            LocalDate tradeDate = marketCalendar.dayOf(order.getExecutedAt());
            fills.add(new CashLedger.Fill(
                    order.getId(),
                    order.getTicker().getSymbol(),
                    order.getType() == OrderType.BUY,
                    order.getQuantity(),
                    entry.getValue(),
                    currencyByOrder.get(entry.getKey()),
                    tradeDate,
                    SettlementRules.settlementDate(venue, tradeDate, settlementDays(venue))));
        }
        return fills;
    }

    private static SettlementVenue venueOf(Order order) {
        if (order.getTicker().getAssetType() == AssetType.CRYPTO) return SettlementVenue.CRYPTO;
        String exchange = order.getTicker().getExchange();
        if (exchange != null && UK_EU_EXCHANGES.contains(exchange.trim().toUpperCase())) {
            return SettlementVenue.UK_EU;
        }
        return SettlementVenue.US;
    }

    /**
     * The days a venue settles on. US trades settle on exchange trading days. UK and EU trades settle on
     * weekdays: Meridian does not carry a UK or EU holiday calendar, so a settlement date spanning one of those
     * closures can read a day early, which docs/settlement.md states.
     */
    private Predicate<LocalDate> settlementDays(SettlementVenue venue) {
        if (venue == SettlementVenue.US) return marketCalendar::isTradingDay;
        return day -> day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY;
    }

    private SettlementResponse toResponse(CashLedger.Report report, LocalDate asOf) {
        TreeSet<String> currencies = new TreeSet<>(report.settled().keySet());
        currencies.addAll(report.unsettled().keySet());

        Map<String, CurrencyCash> cash = new LinkedHashMap<>();
        for (String currency : currencies) {
            BigDecimal settled = report.settled().getOrDefault(currency, BigDecimal.ZERO);
            BigDecimal unsettled = report.unsettled().getOrDefault(currency, BigDecimal.ZERO);
            if (settled.signum() == 0 && unsettled.signum() == 0) continue;
            cash.put(currency, new CurrencyCash(currency, settled, unsettled, settled.add(unsettled)));
        }

        List<PendingSettlement> pending = report.pending().stream()
                .map(p -> new PendingSettlement(p.orderId(), p.symbol(), p.amount(), p.currency(), p.tradeDate(),
                        p.settlementDate(), java.time.temporal.ChronoUnit.DAYS.between(asOf, p.settlementDate())))
                .toList();

        Set<Long> withinYear = report.violationsInWindow(asOf).stream()
                .map(CashLedger.Violation::sellOrderId)
                .collect(java.util.stream.Collectors.toSet());

        List<GoodFaithViolation> violations = report.violations().stream()
                .sorted(Comparator.comparing(CashLedger.Violation::tradeDate).reversed())
                .map(v -> new GoodFaithViolation(v.sellOrderId(), v.buyOrderId(), v.symbol(), v.currency(),
                        v.tradeDate(), v.fundsSettleOn(), v.unsettledUsed(), withinYear.contains(v.sellOrderId())))
                .toList();

        return new SettlementResponse(asOf, List.copyOf(cash.values()), pending, violations, withinYear.size(),
                report.restrictedUntil());
    }
}
