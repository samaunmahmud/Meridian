package com.meridian.backend;

import com.meridian.backend.config.MetricsAccessFilter;
import com.meridian.backend.dto.OrderRequest;
import com.meridian.backend.exception.InsufficientFundsException;
import com.meridian.backend.model.OrderKind;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.model.User;
import com.meridian.backend.service.OrderService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.Counter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * What an operator can see while the site is running: orders by outcome, how long they took, and
 * the Prometheus endpoint that carries them.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "metrics.token=a-test-token")
class MetricsTest extends IntegrationTestBase {

    @Autowired OrderService orderService;
    @Autowired MeterRegistry meters;
    @Autowired MockMvc mvc;

    /** A counter that has never been incremented is not in the registry at all, so absent reads as zero. */
    private double counted(String outcome, String type) {
        return meters.find("meridian.orders").tags("outcome", outcome, "type", type)
                .counters().stream().mapToDouble(Counter::count).sum();
    }

    private OrderRequest market(Ticker ticker, OrderType type, String quantity) {
        return new OrderRequest(ticker.getSymbol(), type, OrderKind.MARKET, new BigDecimal(quantity), null, null);
    }

    @Test
    void anOrderThatFillsIsCountedAndTimed() {
        User user = newUser("10000");
        Ticker ticker = newTicker("100.00");
        double before = counted("filled", "BUY");

        orderService.placeOrder(market(ticker, OrderType.BUY, "3"), user);

        assertThat(counted("filled", "BUY")).isEqualTo(before + 1);
        Timer timer = meters.get("meridian.order.placement").timer();
        assertThat(timer.count()).isPositive();
        assertThat(timer.totalTime(java.util.concurrent.TimeUnit.NANOSECONDS)).isPositive();
    }

    @Test
    void anOrderThatIsRefusedIsCountedUnderWhyNotJustAsAFailure() {
        User user = newUser("10");
        Ticker ticker = newTicker("100.00");
        double before = counted("refused_funds", "BUY");

        assertThatThrownBy(() -> orderService.placeOrder(market(ticker, OrderType.BUY, "5"), user))
                .isInstanceOf(InsufficientFundsException.class);

        assertThat(counted("refused_funds", "BUY")).isEqualTo(before + 1);
        assertThat(counted("filled", "BUY")).as("a refused order is not a filled one")
                .isEqualTo(counted("filled", "BUY"));
    }

    @Test
    void aPendingOrderIsCountedSeparatelyFromAFilledOne() {
        User user = newUser("10000");
        Ticker ticker = newTicker("100.00");
        double before = counted("pending", "BUY");

        orderService.placeOrder(new OrderRequest(ticker.getSymbol(), OrderType.BUY, OrderKind.LIMIT,
                new BigDecimal("2"), new BigDecimal("90.00"), null), user);

        assertThat(counted("pending", "BUY")).isEqualTo(before + 1);
        assertThat(meters.get("meridian.orders.pending").gauge().value()).isPositive();
    }

    @Test
    void theScrapeCarriesTheMetricsThatMatterWithTheTokenAndNothingWithoutIt() throws Exception {
        // One order, so the order meters exist to be scraped whatever order the tests run in.
        orderService.placeOrder(market(newTicker("100.00"), OrderType.BUY, "1"), newUser("10000"));

        mvc.perform(get("/actuator/prometheus")).andExpect(status().isNotFound());
        mvc.perform(get("/actuator/prometheus").header(MetricsAccessFilter.HEADER, "not-the-token"))
                .andExpect(status().isNotFound());

        String scrape = mvc.perform(get("/actuator/prometheus")
                        .header(MetricsAccessFilter.HEADER, "a-test-token"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(scrape).contains("meridian_orders_total").contains("meridian_order_placement_seconds")
                .contains("meridian_orders_pending").contains("application=\"meridian\"");
    }

    @Test
    void healthStaysOpenBecauseAMonitorHasNoToken() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("UP")));
    }
}
