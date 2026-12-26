package com.meridian.backend.service;

import com.meridian.backend.dto.MirrorResponse;
import com.meridian.backend.model.DailyBar;
import com.meridian.backend.model.Order;
import com.meridian.backend.model.OrderStatus;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.model.Portfolio;
import com.meridian.backend.model.User;
import com.meridian.backend.repository.DailyBarRepository;
import com.meridian.backend.repository.OrderRepository;
import com.meridian.backend.service.behaviour.TradingMirror;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;

/**
 * Reads a trader's own filled orders back out and hands them to {@link TradingMirror}.
 *
 * <p>The work here is only gathering: which orders were actually filled, in what order, and what
 * each of their tickers was worth on the days in between. All of the arithmetic is in
 * {@code TradingMirror}, which has no database in it and is checked against an independent
 * implementation on its own.
 *
 * <p>Odean's method needs a price for every position held on every day a sale happened, which is
 * why the daily bars are loaded for the whole set of tickers the trader has ever touched rather
 * than only the ones they sold.
 */
@Service
public class MirrorService {

    /** The reference figure from Odean (1998), across 10,000 US brokerage accounts. */
    public static final double ODEAN_RATIO = 1.51;

    private final PortfolioAccess portfolios;
    private final OrderRepository orders;
    private final DailyBarRepository bars;

    MirrorService(PortfolioAccess portfolios, OrderRepository orders, DailyBarRepository bars) {
        this.portfolios = portfolios;
        this.orders = orders;
        this.bars = bars;
    }

    @Transactional(readOnly = true)
    public MirrorResponse report(User user) {
        Portfolio portfolio = portfolios.getOrCreate(user);
        List<Order> filled = orders.findByPortfolioIdAndStatusOrderByCreatedAtDesc(portfolio.getId(), OrderStatus.FILLED);

        List<TradingMirror.Fill> fills = new ArrayList<>();
        Set<Long> tickerIds = new HashSet<>();
        Map<Long, String> symbols = new HashMap<>();
        for (Order order : filled) {
            if (order.getExecutedAt() == null || order.getTicker() == null || order.getPrice() == null) {
                continue;
            }
            String symbol = order.getTicker().getSymbol();
            tickerIds.add(order.getTicker().getId());
            symbols.put(order.getTicker().getId(), symbol);
            fills.add(new TradingMirror.Fill(order.getExecutedAt(), symbol,
                    order.getType() == OrderType.BUY,
                    order.getQuantity().doubleValue(), order.getPrice().doubleValue()));
        }

        Map<String, NavigableMap<LocalDate, Double>> closes = new HashMap<>();
        for (Long tickerId : tickerIds) {
            NavigableMap<LocalDate, Double> series = new TreeMap<>();
            for (DailyBar bar : bars.findByTickerIdOrderByTradingDayAsc(tickerId)) {
                if (bar.getClosePrice() != null) {
                    series.put(bar.getTradingDay(), bar.getClosePrice().doubleValue());
                }
            }
            if (!series.isEmpty()) {
                closes.put(symbols.get(tickerId), series);
            }
        }

        return toResponse(TradingMirror.of(fills, closes));
    }

    private static MirrorResponse toResponse(TradingMirror.Report report) {
        TradingMirror.Disposition d = report.disposition();
        TradingMirror.HoldTimes h = report.holdTimes();
        TradingMirror.WhatHappenedNext w = report.whatHappenedNext();
        TradingMirror.Activity a = report.activity();
        return new MirrorResponse(
                report.closedPositions(),
                report.headline(),
                new MirrorResponse.Disposition(d.gainsRealised(), d.gainsAvailable(), d.lossesRealised(),
                        d.lossesAvailable(), number(d.pgr()), number(d.plr()), number(d.ratio()),
                        d.saleDays(), d.test().pValue(), d.test().significant(), ODEAN_RATIO, d.summary()),
                new MirrorResponse.HoldTimes(h.winners(), h.losers(), number(h.medianWinnerHours()),
                        number(h.medianLoserHours()), number(h.ratio()), h.test().pValue(),
                        h.test().significant(), h.summary()),
                new MirrorResponse.WhatHappenedNext(w.soldWinners(), w.keptLosers(), number(w.soldWinnersReturn()),
                        number(w.keptLosersReturn()), number(w.cost()), w.days(), w.summary()),
                new MirrorResponse.Activity(a.fills(), a.daysActive(), a.tradesPerMonth(), a.turnover(),
                        a.heldValue(), a.summary()),
                report.limitation());
    }

    /** A figure that could not be worked out goes out as null, never as nought. */
    private static Double number(double value) {
        return Double.isNaN(value) || Double.isInfinite(value) ? null : value;
    }
}
