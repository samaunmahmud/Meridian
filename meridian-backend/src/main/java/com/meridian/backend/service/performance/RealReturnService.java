package com.meridian.backend.service.performance;

import com.meridian.backend.dto.PortfolioResponse;
import com.meridian.backend.dto.RealReturnResponse;
import com.meridian.backend.exception.TickerNotFoundException;
import com.meridian.backend.model.PriceHistory;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.model.User;
import com.meridian.backend.repository.TickerRepository;
import com.meridian.backend.service.BenchmarkService;
import com.meridian.backend.service.PortfolioService;
import com.meridian.backend.service.TimeWeightedReturn;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Answers the question Meridian has not been answering: what did the money actually earn?
 *
 * <p>Three figures go back, and the response spells out what each one is for. The investments' own
 * return (time-weighted, which is what a fund reports and what the benchmark chart already uses),
 * the investor's own return (money-weighted, which is what their capital compounded at), and the
 * same contributions on the same days put into the benchmark instead.
 *
 * <p>Only the last pair is a fair comparison, and the notes say so rather than leaving a reader to
 * draw the usual wrong conclusion from the first pair.
 */
@Service
public class RealReturnService {

    /** Below this the annualised figures are arithmetic rather than information. */
    static final int MIN_DAYS = 30;

    private final PortfolioService portfolios;
    private final BenchmarkService benchmarks;
    private final TickerRepository tickers;
    private final Clock clock;

    public RealReturnService(PortfolioService portfolios, BenchmarkService benchmarks, TickerRepository tickers, Clock clock) {
        this.portfolios = portfolios;
        this.benchmarks = benchmarks;
        this.tickers = tickers;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public RealReturnResponse realReturn(User user, String symbol) {
        Instant now = clock.instant();
        LocalDate today = LocalDate.ofInstant(now, ZoneOffset.UTC);

        List<TimeWeightedReturn.Flow> moved = benchmarks.moneyMoved(user);
        List<Returns.Flow> flows = moved.stream()
                .map(flow -> new Returns.Flow(LocalDate.ofInstant(flow.at(), ZoneOffset.UTC), flow.amount().doubleValue()))
                .toList();

        PortfolioResponse portfolio = portfolios.getPortfolioValuation(user);
        double nowWorth = portfolio.totalValue().doubleValue();
        LocalDate from = flows.isEmpty() ? today : flows.getFirst().on();

        Returns.MoneyWeighted mine = Returns.moneyWeighted(flows, nowWorth, today);
        long days = ChronoUnit.DAYS.between(from, today);

        RealReturnResponse.Matched matched = symbol == null ? null : matched(symbol, flows, today, mine);
        BigDecimal timeWeighted = annualisedTimeWeighted(user, from, today);

        return new RealReturnResponse(
                from, today,
                rate(days >= MIN_DAYS ? mine.rate() : Double.NaN),
                mine.unique(),
                days >= MIN_DAYS ? timeWeighted : null,
                matched,
                money(mine.paidIn()), money(mine.takenOut()), money(nowWorth), money(mine.profit()),
                headline(mine, matched, days),
                notes(mine, matched, days, timeWeighted, (int) flows.stream().filter(f -> f.amount() != 0).count()));
    }

    /** The benchmark's annualised money-weighted return on exactly the investor's own cash flows. */
    private RealReturnResponse.Matched matched(String symbol, List<Returns.Flow> flows, LocalDate today,
                                               Returns.MoneyWeighted mine) {
        Ticker ticker = tickers.findBySymbol(symbol.trim().toUpperCase()).orElseThrow(() -> new TickerNotFoundException(symbol));
        if (flows.isEmpty()) {
            return null;
        }
        NavigableMap<LocalDate, Double> prices = new TreeMap<>();
        Instant openedAt = flows.getFirst().on().atStartOfDay().toInstant(ZoneOffset.UTC);
        for (PriceHistory price : benchmarks.pricesFrom(ticker.getId(), openedAt)) {
            // Several prices on one day: the last one wins, which is that day's close so far.
            prices.put(LocalDate.ofInstant(price.getRecordedAt(), ZoneOffset.UTC), price.getPrice().doubleValue());
        }
        if (prices.isEmpty()) {
            return null;
        }
        Returns.Prices lookup = day -> {
            var entry = prices.floorEntry(day);
            return entry == null ? Double.NaN : entry.getValue();
        };

        Returns.Matched counterfactual = Returns.matched(flows, lookup, today);
        Double difference = mine.available() && counterfactual.rate().available()
                ? (mine.rate() - counterfactual.rate().rate()) * 100
                : null;
        return new RealReturnResponse.Matched(ticker.getSymbol(), ticker.getName(),
                rate(counterfactual.rate().rate()),
                Double.isFinite(counterfactual.endValue()) ? money(counterfactual.endValue()) : null,
                difference == null ? null : BigDecimal.valueOf(difference).setScale(2, RoundingMode.HALF_UP),
                counterfactual.missed());
    }

    /**
     * The investments' own return over the window, annualised so it sits beside the other two.
     *
     * <p>Built from the chained growth the benchmark chart already uses, so the two cannot disagree.
     */
    private BigDecimal annualisedTimeWeighted(User user, LocalDate from, LocalDate today) {
        BenchmarkService.GrowthHistory history = benchmarks.growthHistory(user)
                .since(from.atStartOfDay().toInstant(ZoneOffset.UTC));
        double[] growth = history.growth();
        if (growth.length < 2 || growth[0] <= 0) {
            return null;
        }
        double total = growth[growth.length - 1] / growth[0];
        long days = ChronoUnit.DAYS.between(from, today);
        if (days <= 0 || total <= 0) {
            return null;
        }
        return rate(Math.pow(total, 365.0 / days) - 1);
    }

    private String headline(Returns.MoneyWeighted mine, RealReturnResponse.Matched matched, long days) {
        if (days < MIN_DAYS) {
            return "The account is " + days + (days == 1 ? " day" : " days") + " old. A yearly rate off that little "
                    + "would be arithmetic rather than information, so only the money is shown.";
        }
        if (!mine.available()) {
            return "There is no rate that fits these cash flows, so only the money is shown. "
                    + "What was made or lost is still exact.";
        }
        String own = "Your money compounded at " + percent(mine.rate()) + " a year.";
        if (matched == null || matched.moneyWeighted() == null || matched.difference() == null) {
            return own;
        }
        BigDecimal difference = matched.difference();
        if (difference.abs().compareTo(new BigDecimal("0.50")) < 0) {
            return own + " The same money in " + matched.symbol() + " would have come to much the same thing.";
        }
        return own + " The same money, on the same days, in " + matched.symbol() + " would have compounded at "
                + matched.moneyWeighted().setScale(2, RoundingMode.HALF_UP) + "% — "
                + (difference.signum() > 0 ? "you are ahead by " : "you are behind by ")
                + difference.abs().setScale(2, RoundingMode.HALF_UP) + " points a year.";
    }

    /** What the figures cannot tell you. Every one of these is a thing somebody would otherwise assume. */
    private List<String> notes(Returns.MoneyWeighted mine, RealReturnResponse.Matched matched, long days,
                               BigDecimal timeWeighted, int contributions) {
        List<String> notes = new ArrayList<>();
        if (mine.available() && timeWeighted != null && days >= MIN_DAYS) {
            if (contributions <= 1) {
                // One lump at the start makes the two measures the same thing by construction. Saying
                // so is more use than explaining a gap that is not on the screen.
                notes.add("You paid in once, at the start, so what your money earned and what the "
                        + "investments earned are the same number here. They only come apart once money "
                        + "goes in and out over time.");
            } else {
                notes.add("The gap between your return and the investments' own return is not a score for your "
                        + "timing. Paying money in regularly produces a gap all by itself, whatever the market "
                        + "then does. The comparison worth reading is yours against the benchmark on the same "
                        + "cash flows, because that holds the timing identical.");
            }
        }
        if (!mine.unique()) {
            notes.add("Money went in, came out and went in again, so more than one yearly rate fits these flows. "
                    + "The one shown solves the equation; it is not the only number that does.");
        }
        if (matched != null && matched.missed() > 0) {
            notes.add(matched.missed() + " of your contributions are older than the price record for "
                    + matched.symbol() + ", so the comparison leaves them out on both sides.");
        }
        if (matched != null && matched.moneyWeighted() == null) {
            notes.add("The benchmark comparison has no yearly rate for the same reason yours might not: "
                    + "the cash flows do not admit one.");
        }
        notes.add("This is a paper-trading account. The prices are real and the fills are modelled, so these "
                + "figures measure the decisions, not money that was ever at risk.");
        return List.copyOf(notes);
    }

    private static String percent(double rate) {
        return BigDecimal.valueOf(rate * 100).setScale(2, RoundingMode.HALF_UP) + "%";
    }

    private static BigDecimal rate(double rate) {
        if (Double.isNaN(rate) || Double.isInfinite(rate)) {
            return null;
        }
        return BigDecimal.valueOf(rate * 100).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal money(double amount) {
        if (Double.isNaN(amount) || Double.isInfinite(amount)) {
            return null;
        }
        return BigDecimal.valueOf(amount).setScale(2, RoundingMode.HALF_UP);
    }
}
