package com.meridian.backend.client;

import com.meridian.backend.dto.NewsArticleResponse;
import com.meridian.backend.dto.TickerSearchResult;
import com.meridian.backend.model.SupportedCurrency;

import java.math.BigDecimal;
import java.util.List;

// Where prices come from. The rest of the app only talks to this interface,
// so switching provider (marketdata.provider=finnhub) needs no other change.
//
// Methods return null when the provider simply has no data for the symbol,
// and throw MarketDataUnavailableException when we can't ask right now
// (budget used up / provider rate limit).
public interface MarketDataProvider {

    BigDecimal fetchStockPrice(String symbol);

    /** Latest price of a crypto asset (e.g. "BTC") in USD. */
    BigDecimal fetchCryptoPrice(String symbol);

    /** How many USD one unit of the currency is worth (e.g. EUR -> 1.09). */
    BigDecimal fetchUsdRate(SupportedCurrency currency);

    List<TickerSearchResult> searchSymbols(String query);

    /** Recent articles about a company (or, for crypto, the asset), in any order; empty when there are none. */
    List<NewsArticleResponse> fetchNews(String symbol, boolean crypto);

    /** A stock's cash dividends in USD, past and announced, in any order; empty when it pays none. */
    List<DividendEvent> fetchDividends(String symbol);

    /**
     * The stock's trading day that came with the quote: its range, close and (where the provider has
     * one) volume. Null when the provider cannot give one, which costs nothing but the execution-cost
     * model: it then leaves out whichever part it has no input for.
     */
    default StockBar fetchDailyBar(String symbol) {
        return null;
    }
}
