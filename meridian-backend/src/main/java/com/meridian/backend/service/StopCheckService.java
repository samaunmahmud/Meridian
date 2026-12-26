package com.meridian.backend.service;

import com.meridian.backend.dto.StopCheckResponse;
import com.meridian.backend.model.DailyBar;
import com.meridian.backend.model.Order;
import com.meridian.backend.model.OrderStatus;
import com.meridian.backend.model.PriceHistory;
import com.meridian.backend.model.User;
import com.meridian.backend.repository.DailyBarRepository;
import com.meridian.backend.repository.OrderRepository;
import com.meridian.backend.repository.PriceHistoryRepository;
import com.meridian.backend.service.stops.StopDistance;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Reads the open stops out of the database and asks {@link StopDistance} whether each one is far
 * enough away to survive the share's own ordinary movement.
 *
 * <p>Gathering only: all the arithmetic is in {@code StopDistance}, which has no database in it and
 * is checked against a Monte Carlo of the random walk it models.
 */
@Service
public class StopCheckService {

    /** The holding period the figures are quoted over, unless the caller asks for another. */
    public static final int DEFAULT_DAYS = 20;

    public static final String LIMITATION =
            "These say how often ordinary movement would reach the stop, from this share's own record and "
                    + "from a random walk with no trend. Neither knows anything about the company, and neither "
                    + "is a view on whether the stop is in the right place: a stop that is often touched may "
                    + "still be exactly where you want it if being wrong early is what you are paying for. "
                    + "What they rule out is a stop that is touched by a quiet week.";

    private final PortfolioAccess portfolios;
    private final OrderRepository orders;
    private final DailyBarRepository bars;
    private final PriceHistoryRepository prices;

    public StopCheckService(PortfolioAccess portfolios, OrderRepository orders, DailyBarRepository bars,
                            PriceHistoryRepository prices) {
        this.portfolios = portfolios;
        this.orders = orders;
        this.bars = bars;
        this.prices = prices;
    }

    @Transactional(readOnly = true)
    public StopCheckResponse check(User user, Integer requestedDays) {
        int days = requestedDays == null ? DEFAULT_DAYS : Math.max(1, Math.min(250, requestedDays));
        Long portfolioId = portfolios.getOrCreate(user).getId();

        List<StopCheckResponse.Stop> stops = new ArrayList<>();
        for (Order order : orders.findByPortfolioIdAndStatusOrderByCreatedAtDesc(portfolioId, OrderStatus.PENDING)) {
            if (order.getStopPrice() == null || order.getTicker() == null) {
                continue;
            }
            BigDecimal price = prices.findFirstByTickerIdOrderByRecordedAtDesc(order.getTicker().getId())
                    .map(PriceHistory::getPrice)
                    .orElse(null);
            if (price == null || price.signum() <= 0) {
                continue;
            }
            List<StopDistance.Bar> history = bars.findByTickerIdOrderByTradingDayAsc(order.getTicker().getId()).stream()
                    .filter(StopCheckService::usable)
                    .map(bar -> new StopDistance.Bar(bar.getHigh().doubleValue(), bar.getLow().doubleValue(),
                            bar.getClosePrice().doubleValue()))
                    .toList();

            StopDistance.Movement movement = StopDistance.movement(history);
            StopDistance.Verdict verdict = StopDistance.judge(price.doubleValue(),
                    order.getStopPrice().doubleValue(), history, days);

            stops.add(new StopCheckResponse.Stop(
                    order.getId(), order.getTicker().getSymbol(), order.getTicker().getName(),
                    price, order.getStopPrice(),
                    percent(verdict.stopFraction()),
                    round(verdict.atrMultiple()),
                    percent(movement.dailySigma()),
                    percent(verdict.modelChance()),
                    percent(verdict.historicalChance()),
                    verdict.windows(),
                    verdict.insideTheNoise(),
                    verdict.tailsMatter(),
                    verdict.verdict()));
        }

        // The most exposed first: a stop nearly certain to be touched is the one to look at.
        stops.sort(Comparator.comparing((StopCheckResponse.Stop stop) ->
                stop.historicalChance() != null ? stop.historicalChance()
                        : stop.modelChance() != null ? stop.modelChance() : BigDecimal.valueOf(-1))
                .reversed());
        int inside = (int) stops.stream().filter(StopCheckResponse.Stop::insideTheNoise).count();

        return new StopCheckResponse(List.copyOf(stops), inside, days, headline(stops, inside, days), LIMITATION);
    }

    private static String headline(List<StopCheckResponse.Stop> stops, int inside, int days) {
        if (stops.isEmpty()) {
            return "No open order has a stop on it.";
        }
        if (inside == 0) {
            return "Every stop is outside its share's ordinary movement over " + days + " days.";
        }
        String which = stops.stream().filter(StopCheckResponse.Stop::insideTheNoise)
                .map(StopCheckResponse.Stop::symbol).reduce((a, b) -> a + ", " + b).orElse("");
        return inside + (inside == 1 ? " stop is" : " stops are") + " inside the share's ordinary movement over "
                + days + " days (" + which + "): more likely than not to be touched on an average stretch "
                + "rather than a bad one.";
    }

    /** A bar missing any of its three prices cannot be measured and is dropped rather than guessed at. */
    private static boolean usable(DailyBar bar) {
        return bar.getHigh() != null && bar.getLow() != null && bar.getClosePrice() != null
                && bar.getClosePrice().signum() > 0;
    }

    private static BigDecimal percent(double fraction) {
        if (Double.isNaN(fraction) || Double.isInfinite(fraction)) {
            return null;
        }
        return BigDecimal.valueOf(fraction * 100).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal round(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return null;
        }
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
    }
}
