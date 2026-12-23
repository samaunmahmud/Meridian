package com.meridian.backend.controller;

import com.meridian.backend.dto.ExecutionEstimateResponse;
import com.meridian.backend.dto.MoverResponse;
import com.meridian.backend.dto.MoversResponse;
import com.meridian.backend.market.MarketCalendar;
import com.meridian.backend.market.MarketStatus;
import com.meridian.backend.model.AssetType;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.service.ExecutionModel;
import com.meridian.backend.service.MoversService;
import jakarta.validation.constraints.DecimalMin;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

// Whether stocks and crypto can be traded right now (see MarketCalendar), and what moved most today.
@RestController
@Validated
@RequestMapping("/api/market")
public class MarketController {

    private final MarketCalendar calendar;
    private final MoversService moversService;
    private final ExecutionModel executionModel;

    public MarketController(MarketCalendar calendar, MoversService moversService, ExecutionModel executionModel) {
        this.calendar = calendar;
        this.moversService = moversService;
        this.executionModel = executionModel;
    }

    /**
     * What a market order of this size would cost beyond the price on the screen: half the spread it
     * crosses plus the impact of its own size, both estimated from the ticker's own trading days.
     */
    @GetMapping("/{symbol}/execution-cost")
    public ExecutionEstimateResponse executionCost(@PathVariable String symbol,
                                                   @RequestParam OrderType side,
                                                   @RequestParam @DecimalMin(value = "0.0001") BigDecimal quantity) {
        return executionModel.estimateFor(symbol, side, quantity);
    }

    @GetMapping("/status")
    public Map<String, MarketStatus> status() {
        return Map.of("stocks", calendar.status(AssetType.STOCK), "crypto", calendar.status(AssetType.CRYPTO));
    }

    @GetMapping("/movers")
    public MoversResponse movers(@RequestParam(defaultValue = "5") int limit) {
        return moversService.movers(limit);
    }

    // Today's change for every ticker (same measure as the movers), for the watchlist.
    @GetMapping("/changes")
    public List<MoverResponse> changes() {
        return moversService.changes();
    }
}
