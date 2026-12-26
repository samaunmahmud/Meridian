package com.meridian.backend.service;

import com.meridian.backend.exception.PriceUnavailableException;
import com.meridian.backend.model.PriceHistory;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.repository.PriceHistoryRepository;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/** The latest price of a ticker: the last known one to value things at, or one fresh enough to trade at. */
@Component
class TradePrices {

    private final PriceHistoryRepository priceHistoryRepository;
    private final PriceFreshness priceFreshness;

    TradePrices(PriceHistoryRepository priceHistoryRepository, PriceFreshness priceFreshness) {
        this.priceHistoryRepository = priceHistoryRepository;
        this.priceFreshness = priceFreshness;
    }

    BigDecimal current(Ticker ticker) {
        return priceHistoryRepository.findFirstByTickerIdOrderByRecordedAtDesc(ticker.getId())
                .map(PriceHistory::getPrice)
                .orElseThrow(() -> new PriceUnavailableException(ticker.getSymbol()));
    }

    // The price a market order executes at. Unlike current() (used to show what a
    // holding is worth, where the last known price is the right answer), this refuses a
    // price the feed has stopped refreshing: filling at hours-old data is not a real fill.
    BigDecimal tradable(Ticker ticker) {
        PriceHistory latest = priceHistoryRepository.findFirstByTickerIdOrderByRecordedAtDesc(ticker.getId())
                .orElseThrow(() -> new PriceUnavailableException(ticker.getSymbol()));
        priceFreshness.requireFreshPrice(ticker, latest.getRecordedAt());
        return latest.getPrice();
    }
}
