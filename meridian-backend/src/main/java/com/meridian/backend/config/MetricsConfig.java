package com.meridian.backend.config;

import com.meridian.backend.client.RequestBudget;
import com.meridian.backend.websocket.PriceWebSocketHandler;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;

/**
 * Metrics that watch something the services do not own.
 *
 * <p>The provider's daily allowance is the one that needs a gauge rather than a counter: what an
 * operator wants to know is how much is left before the prices stop refreshing, not how much has
 * been used since the process started.
 */
@Configuration(proxyBeanMethods = false)
public class MetricsConfig {

    private final MeterRegistry registry;
    private final RequestBudget budget;
    private final PriceWebSocketHandler webSockets;

    public MetricsConfig(MeterRegistry registry, RequestBudget budget, PriceWebSocketHandler webSockets) {
        this.registry = registry;
        this.budget = budget;
        this.webSockets = webSockets;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void registerGauges() {
        registry.gauge("meridian.marketdata.budget.remaining", budget, RequestBudget::remainingToday);
        registry.gauge("meridian.websocket.sessions", webSockets, PriceWebSocketHandler::sessionCount);
    }
}
