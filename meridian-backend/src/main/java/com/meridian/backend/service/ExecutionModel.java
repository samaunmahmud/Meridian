package com.meridian.backend.service;

import com.meridian.backend.dto.ExecutionEstimateResponse;
import com.meridian.backend.model.DailyBar;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.exception.InvalidRequestException;
import com.meridian.backend.exception.TickerNotFoundException;
import com.meridian.backend.repository.DailyBarRepository;
import com.meridian.backend.repository.TickerRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Puts a number on what a market order in this ticker costs beyond the price on the screen, from the
 * stock's own trading days. The arithmetic is {@link ExecutionCosts}; this finds its inputs.
 *
 * <p>A limit order never comes here: it rests in the book at a price it chose, so it earns the spread
 * rather than paying it. Market orders, and stops once they trigger, take whatever the market gives.
 */
@Component
public class ExecutionModel {

    private final DailyBarRepository dailyBarRepository;
    private final TickerRepository tickerRepository;
    private final TradePrices prices;

    ExecutionModel(DailyBarRepository dailyBarRepository, TickerRepository tickerRepository, TradePrices prices) {
        this.dailyBarRepository = dailyBarRepository;
        this.tickerRepository = tickerRepository;
        this.prices = prices;
    }

    /** The estimate for a symbol at its current price, for the order ticket. */
    public ExecutionEstimateResponse estimateFor(String symbol, OrderType side, BigDecimal quantity) {
        if (quantity == null || quantity.signum() <= 0) {
            throw new InvalidRequestException("Quantity must be greater than zero");
        }
        Ticker ticker = tickerRepository.findBySymbol(symbol.toUpperCase())
                .orElseThrow(() -> new TickerNotFoundException(symbol));
        return estimate(ticker, side, quantity, prices.current(ticker));
    }

    /**
     * What an order of this size fills at, and the two costs that take it there. With no usable
     * history the cost is zero and {@link ExecutionCosts.Cost#basis()} says so, so a new deployment
     * behaves exactly as Meridian did before: the last traded price, and an honest note about why.
     */
    public ExecutionCosts.Cost costOf(Ticker ticker, OrderType side, BigDecimal quantity, BigDecimal referencePrice) {
        List<DailyBar> bars = dailyBarRepository.findByTickerIdOrderByTradingDayDesc(
                ticker.getId(), PageRequest.of(0, ExecutionCosts.SPREAD_DAYS));
        List<ExecutionCosts.Day> days = oldestFirst(bars);
        Long volume = bars.isEmpty() ? null : bars.getFirst().getVolume();
        return ExecutionCosts.of(side, referencePrice, quantity, ExecutionCosts.spreadFrom(days),
                ExecutionCosts.volatilityFrom(days), volume);
    }

    /**
     * The same estimate with the inputs it was made from, for the order ticket: a trader should see
     * what a trade will cost before placing it, not only afterwards.
     */
    public ExecutionEstimateResponse estimate(Ticker ticker, OrderType side, BigDecimal quantity,
                                              BigDecimal referencePrice) {
        List<DailyBar> bars = dailyBarRepository.findByTickerIdOrderByTradingDayDesc(
                ticker.getId(), PageRequest.of(0, ExecutionCosts.SPREAD_DAYS));
        List<ExecutionCosts.Day> days = oldestFirst(bars);
        Long volume = bars.isEmpty() ? null : bars.getFirst().getVolume();
        ExecutionCosts.Cost cost = ExecutionCosts.of(side, referencePrice, quantity,
                ExecutionCosts.spreadFrom(days), ExecutionCosts.volatilityFrom(days), volume);
        return new ExecutionEstimateResponse(ticker.getSymbol(), side, quantity, cost.referencePrice(),
                cost.fillPrice(), cost.spreadCost(), cost.impactCost(), cost.totalCost(),
                cost.totalFor(quantity), cost.totalBps(), cost.basis(), days.size(), volume);
    }

    /** The repository hands back the newest day first; the estimators walk the days in order. */
    private static List<ExecutionCosts.Day> oldestFirst(List<DailyBar> bars) {
        List<ExecutionCosts.Day> days = new ArrayList<>(bars.size());
        for (int i = bars.size() - 1; i >= 0; i--) {
            DailyBar bar = bars.get(i);
            days.add(new ExecutionCosts.Day(bar.getTradingDay(), bar.getHigh(), bar.getLow(), bar.getClosePrice()));
        }
        return days;
    }
}
