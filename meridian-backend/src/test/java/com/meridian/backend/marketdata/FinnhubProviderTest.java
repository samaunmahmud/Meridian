package com.meridian.backend.marketdata;

import com.meridian.backend.MutableClock;
import com.meridian.backend.client.FinnhubProvider;
import com.meridian.backend.client.RequestBudget;
import com.meridian.backend.config.MarketDataProperties;
import com.meridian.backend.dto.TickerSearchResult;
import com.meridian.backend.exception.MarketDataUnavailableException;
import com.meridian.backend.exception.MarketDataUnreachableException;
import com.meridian.backend.model.SupportedCurrency;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class FinnhubProviderTest {

    private MockRestServiceServer server;
    private FinnhubProvider provider;
    private MutableClock clock;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        MarketDataProperties props = new MarketDataProperties();
        props.setProvider("finnhub");
        clock = new MutableClock(Instant.parse("2026-09-19T10:00:00Z"));
        RequestBudget budget = new RequestBudget(props, clock);
        provider = new FinnhubProvider(builder, budget, "secret-key", "https://finnhub.io/api/v1", clock);
    }

    @Test
    void readsTheCurrentPriceAndSendsTheApiKeyAsAHeader() {
        server.expect(requestTo(containsString("/quote?symbol=NVDA")))
                .andExpect(header("X-Finnhub-Token", "secret-key"))
                .andRespond(withSuccess("{\"c\":482.31,\"d\":1.2,\"dp\":0.25,\"h\":490,\"l\":470,\"o\":475,\"pc\":481.11}", MediaType.APPLICATION_JSON));

        assertThat(provider.fetchStockPrice("NVDA")).isEqualByComparingTo("482.31");
    }

    @Test
    void unknownSymbolsComeBackAsZerosAndBecomeNull() {
        server.expect(requestTo(containsString("/quote"))).andRespond(withSuccess("{\"c\":0,\"d\":null,\"dp\":null}", MediaType.APPLICATION_JSON));

        assertThat(provider.fetchStockPrice("NOPE")).isNull();
    }

    @Test
    void cryptoIsQuotedOnAnExchangePair() {
        server.expect(requestTo(containsString("symbol=BINANCE:BTCUSDT"))).andRespond(withSuccess("{\"c\":96420.5}", MediaType.APPLICATION_JSON));

        assertThat(provider.fetchCryptoPrice("BTC")).isEqualByComparingTo("96420.5");
    }

    @Test
    void ratesComeFromFrankfurterWithoutTheFinnhubKey() {
        server.expect(requestTo("https://api.frankfurter.dev/v1/latest?base=USD&symbols=EUR,GBP"))
                .andExpect(request -> assertThat(request.getHeaders().containsHeader("X-Finnhub-Token")).isFalse())
                .andRespond(withSuccess("{\"amount\":1.0,\"base\":\"USD\",\"date\":\"2026-10-09\",\"rates\":{\"EUR\":0.8,\"GBP\":0.5}}", MediaType.APPLICATION_JSON));

        assertThat(provider.fetchUsdRate(SupportedCurrency.EUR)).isEqualByComparingTo("1.25");
        server.verify();
    }

    @Test
    void ratesDoNotUseTheFinnhubAllowance() {
        MarketDataProperties props = new MarketDataProperties();
        props.setProvider("finnhub");
        props.setDailyRequestBudget(1);
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer fx = MockRestServiceServer.bindTo(builder).build();
        FinnhubProvider limited = new FinnhubProvider(builder, new RequestBudget(props, clock), "k", "https://finnhub.io/api/v1", clock);
        fx.expect(requestTo(containsString("/latest"))).andRespond(withSuccess("{\"rates\":{\"EUR\":0.8}}", MediaType.APPLICATION_JSON));
        fx.expect(requestTo(containsString("/quote"))).andRespond(withSuccess("{\"c\":10}", MediaType.APPLICATION_JSON));

        limited.fetchUsdRate(SupportedCurrency.EUR);

        assertThat(limited.fetchStockPrice("NVDA")).isEqualByComparingTo("10"); // the one allowed request is still there
    }

    @Test
    void anUnreachableRateServiceIsReportedAsUnreachable() {
        server.expect(requestTo(containsString("/latest"))).andRespond(withStatus(HttpStatus.BAD_GATEWAY));

        assertThatThrownBy(() -> provider.fetchUsdRate(SupportedCurrency.EUR)).isInstanceOf(MarketDataUnreachableException.class);
    }

    @Test
    void oneRatesReplyServesEveryCurrencyOfARefresh() {
        server.expect(ExpectedCount.once(), requestTo(containsString("/latest?base=USD")))
                .andRespond(withSuccess("{\"base\":\"USD\",\"rates\":{\"EUR\":0.8,\"GBP\":0.5}}", MediaType.APPLICATION_JSON));

        assertThat(provider.fetchUsdRate(SupportedCurrency.EUR)).isEqualByComparingTo("1.25");
        assertThat(provider.fetchUsdRate(SupportedCurrency.GBP)).isEqualByComparingTo("2");

        server.verify(); // exactly one request
    }

    @Test
    void theNextRefreshAsksAgain() {
        server.expect(requestTo(containsString("/latest")))
                .andRespond(withSuccess("{\"rates\":{\"EUR\":0.8}}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(containsString("/latest")))
                .andRespond(withSuccess("{\"rates\":{\"EUR\":0.5}}", MediaType.APPLICATION_JSON));

        assertThat(provider.fetchUsdRate(SupportedCurrency.EUR)).isEqualByComparingTo("1.25");
        clock.advance(java.time.Duration.ofSeconds(61));
        assertThat(provider.fetchUsdRate(SupportedCurrency.EUR)).isEqualByComparingTo("2");

        server.verify();
    }

    @Test
    void invertsTheForexQuoteIntoUsdPerUnit() {
        // The feed says 0.9174... EUR per 1 USD; we need USD per 1 EUR (~1.09)
        server.expect(requestTo(containsString("/latest?base=USD")))
                .andRespond(withSuccess("{\"base\":\"USD\",\"rates\":{\"EUR\":0.9174311926,\"GBP\":0.7874015748}}", MediaType.APPLICATION_JSON));

        BigDecimal eurInUsd = provider.fetchUsdRate(SupportedCurrency.EUR);

        assertThat(eurInUsd.doubleValue()).isCloseTo(1.09, within(0.0001));
    }

    @Test
    void mapsSearchResults() {
        server.expect(requestTo(containsString("/search?q=apple"))).andRespond(withSuccess(
                "{\"count\":2,\"result\":[{\"description\":\"APPLE INC\",\"displaySymbol\":\"AAPL\",\"symbol\":\"AAPL\",\"type\":\"Common Stock\"},{\"description\":\"\",\"symbol\":\"\"}]}",
                MediaType.APPLICATION_JSON));

        List<TickerSearchResult> results = provider.searchSymbols("apple");

        assertThat(results).containsExactly(new TickerSearchResult("AAPL", "APPLE INC", "Common Stock"));
    }

    @Test
    void aTooManyRequestsReplyBlocksFurtherCalls() {
        server.expect(ExpectedCount.once(), requestTo(containsString("/quote"))).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

        assertThatThrownBy(() -> provider.fetchStockPrice("NVDA")).isInstanceOf(MarketDataUnavailableException.class);
        assertThatThrownBy(() -> provider.fetchStockPrice("NVDA")).isInstanceOf(MarketDataUnavailableException.class);

        server.verify(); // only the first call reached the network
    }
}
