package com.meridian.backend.service;

import com.meridian.backend.dto.TaxReportResponse;
import com.meridian.backend.dto.TaxReportResponse.BuyBack;
import com.meridian.backend.dto.TaxReportResponse.Match;
import com.meridian.backend.dto.TaxReportResponse.Sale;
import com.meridian.backend.exception.InvalidRequestException;
import com.meridian.backend.model.Order;
import com.meridian.backend.model.OrderStatus;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.model.User;
import com.meridian.backend.repository.OrderRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/** What a UK investor would report for a tax year, had these trades been real. The matching itself is in CapitalGains. */
@Service
public class TaxReportService {

    // A tax year and "the same day" are the investor's, not New York's.
    private static final ZoneId UK = ZoneId.of("Europe/London");

    private final PortfolioAccess access;
    private final OrderRepository orders;
    private final FxRateService fxRates;
    private final Clock clock;

    public TaxReportService(PortfolioAccess access, OrderRepository orders, FxRateService fxRates, Clock clock) {
        this.access = access;
        this.orders = orders;
        this.fxRates = fxRates;
        this.clock = clock;
    }

    /** `yearLabel` is like "2026-27"; null means the current tax year. */
    @Transactional
    public TaxReportResponse report(User user, String yearLabel) {
        List<Order> filled = orders.findByPortfolioIdAndStatusOrderByCreatedAtDesc(access.getOrCreate(user).getId(), OrderStatus.FILLED);
        LocalDate today = LocalDate.ofInstant(clock.instant(), UK);
        TaxYear current = TaxYear.of(today);
        TaxYear first = filled.stream().map(o -> TaxYear.of(dayOf(o))).min(Comparator.naturalOrder()).orElse(current);
        TaxYear year = yearLabel == null ? current : TaxYear.parse(yearLabel);
        if (year.compareTo(first) < 0 || year.compareTo(current) > 0) {
            throw new InvalidRequestException("There are no trades in " + year.label());
        }

        // Every year's trades are needed: the pool carries on from one year to the next, and a sale in March can be
        // matched with a purchase in April.
        int estimatedRates = (int) filled.stream().filter(o -> o.getUsdPerGbp() == null).count();
        BigDecimal rateNow = estimatedRates == 0 ? null : fxRates.latestUsdPerGbp();
        Map<Ticker, List<CapitalGains.Trade>> trades = new LinkedHashMap<>();
        for (Order order : filled) {
            BigDecimal usdPerGbp = order.getUsdPerGbp() == null ? rateNow : order.getUsdPerGbp();
            BigDecimal fee = order.getFeeAmount() == null ? BigDecimal.ZERO : order.getFeeAmount();
            trades.computeIfAbsent(order.getTicker(), t -> new ArrayList<>()).add(new CapitalGains.Trade(
                    order.getType() == OrderType.BUY, dayOf(order), order.getQuantity(),
                    Amounts.valueOf(order.getPrice(), order.getQuantity()).divide(usdPerGbp, MathContext.DECIMAL128),
                    fee.divide(usdPerGbp, MathContext.DECIMAL128)));
        }

        List<Sale> sales = new ArrayList<>();
        List<BuyBack> buyBacks = new ArrayList<>();
        trades.forEach((ticker, list) -> {
            for (CapitalGains.Disposal d : CapitalGains.of(list).disposals()) {
                if (year.contains(d.date())) sales.add(saleOf(ticker, d));
                LocalDate until = d.date().plusDays(CapitalGains.BUY_BACK_DAYS);
                if (until.isBefore(today)) continue;
                d.matches().stream().filter(m -> m.rule() == CapitalGains.Rule.POOL).findFirst()
                        .ifPresent(m -> buyBacks.add(new BuyBack(ticker.getSymbol(), d.date(), until, m.quantity())));
            }
        });
        sales.sort(Comparator.comparing(Sale::date).reversed().thenComparing(Sale::symbol));
        buyBacks.sort(Comparator.comparing(BuyBack::until).thenComparing(BuyBack::symbol));

        BigDecimal gains = sales.stream().map(Sale::gain).filter(g -> g.signum() > 0).reduce(new BigDecimal("0.00"), BigDecimal::add);
        BigDecimal losses = sales.stream().map(Sale::gain).filter(g -> g.signum() < 0).reduce(new BigDecimal("0.00"), BigDecimal::add).negate();
        BigDecimal net = gains.subtract(losses);
        List<String> years = IntStream.rangeClosed(0, current.start() - first.start())
                .mapToObj(back -> new TaxYear(current.start() - back).label()).toList();

        TaxYear.Rates rates = year.rates();
        BigDecimal taxable = rates == null ? null : net.subtract(rates.allowance()).max(new BigDecimal("0.00"));
        return new TaxReportResponse(year.label(), years, year.from(), year.to(),
                sales.stream().map(Sale::proceeds).reduce(new BigDecimal("0.00"), BigDecimal::add), gains, losses, net,
                rates == null ? null : rates.allowance(), taxable,
                rates == null ? null : rates.basic(), rates == null ? null : rates.higher(),
                rates == null ? null : percentOf(taxable, rates.basic()), rates == null ? null : percentOf(taxable, rates.higher()),
                sales, buyBacks, estimatedRates);
    }

    private static LocalDate dayOf(Order order) {
        return LocalDate.ofInstant(order.getExecutedAt(), UK);
    }

    private static Sale saleOf(Ticker ticker, CapitalGains.Disposal d) {
        List<Match> matches = d.matches().stream()
                .map(m -> new Match(m.rule().name(), m.boughtOn(), m.quantity(), CapitalGains.pence(m.cost()))).toList();
        return new Sale(ticker.getSymbol(), ticker.getName(), d.date(), d.quantity(), CapitalGains.pence(d.proceeds()),
                d.costs(), CapitalGains.pence(d.fee()), d.gain(), matches);
    }

    private static BigDecimal percentOf(BigDecimal amount, BigDecimal percent) {
        return CapitalGains.pence(amount.multiply(percent).movePointLeft(2));
    }
}
