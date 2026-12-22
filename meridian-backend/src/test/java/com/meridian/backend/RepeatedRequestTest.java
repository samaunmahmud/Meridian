package com.meridian.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.meridian.backend.dto.OrderRequest;
import com.meridian.backend.dto.OrderResponse;
import com.meridian.backend.model.OrderKind;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.model.SupportedCurrency;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.model.User;
import com.meridian.backend.service.IdempotencyService;
import com.meridian.backend.service.PortfolioService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockCookie;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The connection drops after an order is placed but before the answer arrives, so the browser sends it again. With the
 * same Idempotency-Key the second copy must get the first answer and must not move any money.
 */
@AutoConfigureMockMvc
class RepeatedRequestTest extends IntegrationTestBase {

    private static final AtomicInteger NEXT_IP = new AtomicInteger();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired PortfolioService portfolioService;
    @Autowired IdempotencyService idempotency;

    private record Account(User user, Cookie session) {
    }

    /** Signs up through the API; the account starts with $10,000. */
    private Account signUp() throws Exception {
        String email = UUID.randomUUID() + "@test.io";
        MockHttpServletResponse response = send(HttpMethod.POST, "/api/auth/register", null, null,
                Map.of("email", email, "password", "correct-horse-battery"));
        Account account = new Account(userRepository.findByEmail(email).orElseThrow(),
                MockCookie.parse(response.getHeader("Set-Cookie")));
        walletService.getWallets(account.user()); // the portfolio is created the first time it is looked at
        return account;
    }

    private MockHttpServletResponse send(HttpMethod method, String url, Account from, String key, Object body) throws Exception {
        String ip = "10.60.0." + (NEXT_IP.incrementAndGet() % 250 + 1);
        MockHttpServletRequestBuilder request = MockMvcRequestBuilders.request(method, url)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body))
                .header("X-Requested-With", "meridian")
                .with(r -> { r.setRemoteAddr(ip); return r; });
        if (from != null) request.cookie(from.session());
        if (key != null) request.header("Idempotency-Key", key);
        return mvc.perform(request).andReturn().getResponse();
    }

    private static Map<String, Object> buy(Ticker ticker, int quantity) {
        return Map.of("symbol", ticker.getSymbol(), "type", "BUY", "kind", "MARKET", "quantity", quantity);
    }

    private JsonNode body(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        return json.readTree(response.getContentAsString());
    }

    private int ordersOf(Account account) {
        return portfolioService.getOrderHistory(account.user()).size();
    }

    @Test
    void anOrderSentAgainWithItsKeyGetsTheFirstAnswerAndIsPlacedOnce() throws Exception {
        Account account = signUp();
        Ticker ticker = newTicker("100.00");
        String key = UUID.randomUUID().toString();

        JsonNode first = body(send(HttpMethod.POST, "/api/orders", account, key, buy(ticker, 2)));
        setPrice(ticker, "150.00"); // the price has moved on; the first answer must still come back
        JsonNode again = body(send(HttpMethod.POST, "/api/orders", account, key, buy(ticker, 2)));

        assertThat(again).isEqualTo(first);
        assertThat(ordersOf(account)).isEqualTo(1);
        assertThat(balance(account.user(), SupportedCurrency.USD)).isEqualByComparingTo("9799.00"); // 2 x $100 + $1 fee
    }

    @Test
    void differentKeysOrNoKeyAreSeparateOrders() throws Exception {
        Account account = signUp();
        Ticker ticker = newTicker("100.00");

        body(send(HttpMethod.POST, "/api/orders", account, "key-one", buy(ticker, 1)));
        body(send(HttpMethod.POST, "/api/orders", account, "key-two", buy(ticker, 1)));
        body(send(HttpMethod.POST, "/api/orders", account, null, buy(ticker, 1)));
        body(send(HttpMethod.POST, "/api/orders", account, null, buy(ticker, 1)));

        assertThat(ordersOf(account)).isEqualTo(4);
    }

    @Test
    void aKeyUsedForADifferentRequestIsRefused() throws Exception {
        Account account = signUp();
        Ticker ticker = newTicker("100.00");
        body(send(HttpMethod.POST, "/api/orders", account, "same-key", buy(ticker, 1)));

        assertThat(send(HttpMethod.POST, "/api/orders", account, "same-key", buy(ticker, 5)).getStatus()).isEqualTo(422);
        assertThat(send(HttpMethod.POST, "/api/wallets/deposit", account, "same-key",
                Map.of("currency", "USD", "amount", 1)).getStatus()).isEqualTo(422);
        assertThat(ordersOf(account)).isEqualTo(1);
        assertThat(balance(account.user(), SupportedCurrency.USD)).isEqualByComparingTo("9899.00");
    }

    @Test
    void aRefusedOrderIsNotRememberedSoItCanBeTriedAgain() throws Exception {
        Account account = signUp();
        Ticker ticker = newTicker("6000.00");
        assertThat(send(HttpMethod.POST, "/api/orders", account, "try-again", buy(ticker, 2)).getStatus())
                .isBetween(400, 499); // $12,000 is more than the account has

        body(send(HttpMethod.POST, "/api/wallets/deposit", account, "top-up", Map.of("currency", "USD", "amount", 5000)));
        body(send(HttpMethod.POST, "/api/orders", account, "try-again", buy(ticker, 2)));

        assertThat(ordersOf(account)).isEqualTo(1);
    }

    @Test
    void twoPeopleCanUseTheSameKey() throws Exception {
        Ticker ticker = newTicker("100.00");
        Account one = signUp();
        Account two = signUp();

        JsonNode first = body(send(HttpMethod.POST, "/api/orders", one, "shared", buy(ticker, 1)));
        JsonNode second = body(send(HttpMethod.POST, "/api/orders", two, "shared", buy(ticker, 1)));

        assertThat(second.get("id")).isNotEqualTo(first.get("id"));
        assertThat(ordersOf(two)).isEqualTo(1);
    }

    @Test
    void depositsWithdrawalsConversionsAndRecurringBuysAreDoneOnceToo() throws Exception {
        Account account = signUp();
        setFxRate(SupportedCurrency.EUR, "1.10");
        Ticker ticker = newTicker("100.00");

        for (int copy = 0; copy < 2; copy++) {
            body(send(HttpMethod.POST, "/api/wallets/deposit", account, "d", Map.of("currency", "GBP", "amount", 70)));
            body(send(HttpMethod.POST, "/api/wallets/withdraw", account, "w", Map.of("currency", "GBP", "amount", 20)));
            body(send(HttpMethod.POST, "/api/wallets/convert", account, "c",
                    Map.of("fromCurrency", "USD", "toCurrency", "EUR", "amount", 110)));
            body(send(HttpMethod.POST, "/api/portfolio/deposit", account, "pd", Map.of("amount", 30)));
            body(send(HttpMethod.POST, "/api/portfolio/withdraw", account, "pw", Map.of("amount", 10)));
            body(send(HttpMethod.POST, "/api/recurring-orders", account, "r",
                    Map.of("symbol", ticker.getSymbol(), "amount", 50, "frequency", "WEEKLY")));
        }

        assertThat(balance(account.user(), SupportedCurrency.GBP)).isEqualByComparingTo("50");
        assertThat(balance(account.user(), SupportedCurrency.USD)).isEqualByComparingTo("9910"); // 10000 - 110 + 30 - 10
        assertThat(jdbc.queryForObject("select count(*) from recurring_orders where portfolio_id = ?", Integer.class,
                portfolioOf(account.user()).getId())).isEqualTo(1);
    }

    @Test
    void changingAPendingOrderTwiceGivesTheSameReplacementInsteadOfAnError() throws Exception {
        Account account = signUp();
        Ticker ticker = newTicker("100.00");
        long id = body(send(HttpMethod.POST, "/api/orders", account, "place", Map.of("symbol", ticker.getSymbol(),
                "type", "BUY", "kind", "LIMIT", "quantity", 1, "limitPrice", 90))).get("id").asLong();
        Map<String, Object> terms = Map.of("quantity", 2, "limitPrice", 85);

        JsonNode first = body(send(HttpMethod.PUT, "/api/orders/" + id, account, "change", terms));
        JsonNode again = body(send(HttpMethod.PUT, "/api/orders/" + id, account, "change", terms));

        assertThat(again).isEqualTo(first);
        assertThat(portfolioService.getOpenOrders(account.user())).hasSize(1);
    }

    @Test
    void anEmptyKeyIsRefusedRatherThanIgnored() throws Exception {
        Account account = signUp();
        assertThat(send(HttpMethod.POST, "/api/orders", account, " ", buy(newTicker("100.00"), 1)).getStatus()).isEqualTo(400);
        assertThat(ordersOf(account)).isZero();
    }

    @Test
    void twentyCopiesAtTheSameMomentAllGetAnAnswerAndPlaceOneOrder() throws Exception {
        User user = newUser("10000.00");
        OrderRequest request = new OrderRequest(newTicker("100.00").getSymbol(), OrderType.BUY, OrderKind.MARKET,
                BigDecimal.ONE, null, null);

        int answered = runConcurrently(20, () -> idempotency.once(user, "burst", "place order", request, OrderResponse.class,
                () -> portfolioService.placeOrder(request, user)));

        assertThat(answered).isEqualTo(20);
        assertThat(portfolioService.getOrderHistory(user)).hasSize(1);
        assertThat(portfolioOf(user).getCashBalance()).isEqualByComparingTo("9899.00");
    }

    @Test
    void ifTheAnswerCannotBeSavedTheMoneyDoesNotMoveEither() {
        User user = newUser("10000.00");
        String tooLong = "x".repeat(5000);

        assertThatThrownBy(() -> idempotency.once(user, "k", "deposit", "request", String.class, () -> {
            walletService.deposit(SupportedCurrency.USD, BigDecimal.TEN, user);
            return tooLong; // does not fit in the response column
        })).isInstanceOf(RuntimeException.class);

        assertThat(portfolioOf(user).getCashBalance()).isEqualByComparingTo("10000.00");
    }

    @Test
    void onlyKeysOlderThanADayAreClearedAway() {
        User user = newUser("10000.00");
        for (String key : new String[]{"old", "recent"}) {
            idempotency.once(user, key, "note", key, String.class, () -> "done");
        }
        jdbc.update("update idempotency_keys set created_at = dateadd('HOUR', -25, created_at) where user_id = ? and id = "
                + "(select min(id) from idempotency_keys where user_id = ?)", user.getId(), user.getId());

        idempotency.forgetOld();

        assertThat(jdbc.queryForObject("select count(*) from idempotency_keys where user_id = ?", Integer.class, user.getId()))
                .isEqualTo(1);
        assertThat(idempotency.once(user, "recent", "note", "recent", String.class, () -> "done again")).isEqualTo("done");
        assertThat(idempotency.once(user, "old", "note", "old", String.class, () -> "done again")).isEqualTo("done again");
    }
}
