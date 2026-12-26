package com.meridian.backend;

import com.meridian.backend.dto.OrderRequest;
import com.meridian.backend.dto.RiskResponse;
import com.meridian.backend.dto.RiskResponse.Check;
import com.meridian.backend.dto.RiskResponse.CheckId;
import com.meridian.backend.exception.InvalidRequestException;
import com.meridian.backend.exception.TickerNotFoundException;
import com.meridian.backend.market.MarketCalendar;
import com.meridian.backend.model.AssetType;
import com.meridian.backend.model.OrderKind;
import com.meridian.backend.model.OrderType;
import com.meridian.backend.model.PortfolioSnapshot;
import com.meridian.backend.model.PriceHistory;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.model.User;
import com.meridian.backend.repository.PortfolioSnapshotRepository;
import com.meridian.backend.service.PortfolioService;
import com.meridian.backend.service.OrderService;
import com.meridian.backend.service.RiskService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class RiskTest extends IntegrationTestBase {

    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final BigDecimal CENT = new BigDecimal("0.01");

    @Autowired RiskService riskService;
    @Autowired PortfolioService portfolioService;
    @Autowired OrderService orderService;
    @Autowired PortfolioSnapshotRepository snapshotRepository;
    @Autowired MarketCalendar marketCalendar;

    private void snapshot(User user, double value, Instant at) {
        snapshotRepository.save(new PortfolioSnapshot(portfolioOf(user), scaled(value), at));
    }

    private static BigDecimal scaled(double value) {
        return BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP);
    }

    private static Instant afternoon(LocalDate day) {
        return day.atTime(15, 0).atZone(NEW_YORK).toInstant();
    }

    /** The last {@code n} trading days before today, oldest first. */
    private List<LocalDate> tradingDays(int n) {
        List<LocalDate> days = new ArrayList<>();
        for (LocalDate d = marketCalendar.dayOf(Instant.now()).minusDays(1); days.size() < n; d = d.minusDays(1)) {
            if (marketCalendar.isTradingDay(d)) days.add(0, d);
        }
        return days;
    }

    /** One value a day: the portfolio goes +2%, -1%, +2%... and the ticker exactly half as far. */
    private void zigzag(User user, Ticker ticker, List<LocalDate> days) {
        double value = 10000;
        double price = 100;
        for (int i = 0; i < days.size(); i++) {
            if (i > 0) {
                value *= i % 2 == 1 ? 1.02 : 0.99;
                price *= i % 2 == 1 ? 1.01 : 0.995;
            }
            snapshot(user, value, afternoon(days.get(i)));
            priceHistoryRepository.save(new PriceHistory(ticker, scaled(price), afternoon(days.get(i)).minusSeconds(60)));
        }
    }

    @Test
    void measuresVolatilityRatiosAndBetaFromDailyCloses() {
        User user = newUser("10000.00");
        Ticker spy = newTicker("100.00");
        zigzag(user, spy, tradingDays(23)); // 22 returns: mean 0.5%, sample deviation 1.5% * sqrt(22/21)

        RiskResponse r = riskService.report(user, spy.getSymbol().toLowerCase(), "ALL");

        assertThat(r.dailyReturns()).isEqualTo(22);
        assertThat(r.volatility()).isCloseTo(new BigDecimal("24.37"), within(CENT));
        assertThat(r.sharpe()).isCloseTo(new BigDecimal("5.17"), within(CENT));
        assertThat(r.sortino()).isGreaterThan(r.sharpe()); // most of the movement was upwards
        assertThat(r.benchmark().symbol()).isEqualTo(spy.getSymbol());
        assertThat(r.benchmark().beta()).isCloseTo(new BigDecimal("2.00"), within(CENT));
        assertThat(r.benchmark().volatility()).isCloseTo(new BigDecimal("12.19"), within(CENT));
        assertThat(r.drawdown().max()).isCloseTo(new BigDecimal("-1.00"), within(CENT));
    }

    @Test
    void weekendsAndTodayAreNotTradingDays() {
        User user = newUser("10000.00");
        Ticker spy = newTicker("100.00");
        List<LocalDate> days = tradingDays(23);
        zigzag(user, spy, days);
        LocalDate saturday = days.get(0);
        while (saturday.getDayOfWeek().getValue() != 6) saturday = saturday.plusDays(1);
        snapshot(user, 12345, afternoon(saturday));
        snapshot(user, 9000, Instant.now());

        RiskResponse r = riskService.report(user, null, null);

        assertThat(r.dailyReturns()).isEqualTo(22);
        assertThat(r.volatility()).isCloseTo(new BigDecimal("24.37"), within(CENT));
        assertThat(r.benchmark()).isNull();
        assertThat(r.drawdown().current()).isNegative(); // a drawdown does count what has happened today
    }

    @Test
    void aGapInTheHistoryIsNotOneDaysReturn() {
        User user = newUser("10000.00");
        Ticker spy = newTicker("100.00");
        List<LocalDate> days = new ArrayList<>(tradingDays(24));
        days.remove(10); // the server was off that day
        zigzag(user, spy, days);

        RiskResponse r = riskService.report(user, spy.getSymbol(), "ALL");
        assertThat(r.dailyReturns()).isEqualTo(21); // 23 closes, and the pair around the gap is skipped
        assertThat(r.benchmark().beta()).isCloseTo(new BigDecimal("2.00"), within(CENT));
    }

    @Test
    void aFewDaysAreNotEnoughForYearlyFigures() {
        User user = newUser("10000.00");
        Ticker spy = newTicker("100.00");
        zigzag(user, spy, tradingDays(6));

        RiskResponse r = riskService.report(user, spy.getSymbol(), "ALL");
        assertThat(r.dailyReturns()).isEqualTo(5);
        assertThat(r.daysNeeded()).isEqualTo(20);
        assertThat(r.volatility()).isNull();
        assertThat(r.sharpe()).isNull();
        assertThat(r.sortino()).isNull();
        assertThat(r.benchmark().beta()).isNull();
        assertThat(r.drawdown().max()).isNegative(); // a fall is a fact, however short the history
    }

    @Test
    void takingMoneyOutIsNotADrawdown() {
        User user = newUser("10000.00");
        Instant now = Instant.now();
        snapshot(user, 10000, now.minusSeconds(60));
        portfolioService.withdraw(new BigDecimal("6000.00"), user);
        snapshot(user, 4000, now.plusSeconds(60));

        RiskResponse.Drawdown d = riskService.report(user, null, "ALL").drawdown();
        assertThat(d.max()).isEqualByComparingTo("0");
        assertThat(d.peakAt()).isNull();
    }

    @Test
    void theChartKeepsTheLowestPointWhenItIsThinned() {
        User user = newUser("10000.00");
        Instant start = Instant.now().minusSeconds(1000);
        for (int i = 0; i < 1000; i++) snapshot(user, i == 501 ? 7000 : 10000, start.plusSeconds(i));

        RiskResponse.Drawdown d = riskService.report(user, null, "ALL").drawdown();
        assertThat(d.max()).isEqualByComparingTo("-30.00");
        assertThat(d.points()).hasSizeBetween(2, 301);
        assertThat(d.points()).anySatisfy(p -> assertThat(p.value()).isEqualByComparingTo("-30.00"));
        assertThat(d.points()).isSortedAccordingTo((a, b) -> a.at().compareTo(b.at()));
    }

    @Test
    void checksHowTodaysMoneyIsSpread() {
        User user = newUser("10000.00");
        assertThat(riskService.report(user, null, null).checks()).isEmpty(); // nothing held, nothing to check

        Ticker stock = newTicker("100.00");
        Ticker coin = newTicker("100.00");
        coin.setAssetType(AssetType.CRYPTO);
        tickerRepository.save(coin);
        buy(user, stock, "40");
        buy(user, coin, "10");

        List<Check> checks = riskService.report(user, null, null).checks();
        assertThat(checks).extracting(Check::id)
                .containsExactly(CheckId.LARGEST_HOLDING, CheckId.SPREAD, CheckId.CRYPTO, CheckId.FEES);

        Check largest = checks.get(0);
        assertThat(largest.symbol()).isEqualTo(stock.getSymbol());
        assertThat(largest.value()).isBetween(new BigDecimal("40.00"), new BigDecimal("40.10")); // of everything, cash included
        assertThat(largest.passed()).isFalse();
        assertThat(checks.get(1).value()).isEqualByComparingTo("1.5"); // 80/20 between two is worth 1.47 equal holdings
        assertThat(checks.get(1).passed()).isFalse();
        assertThat(checks.get(2).value()).isBetween(new BigDecimal("10.00"), new BigDecimal("10.10"));
        assertThat(checks.get(2).passed()).isTrue();
        assertThat(checks.get(3).value()).isEqualByComparingTo("0.13"); // $10 + $2.50 of commission on $10,000
        assertThat(checks.get(3).passed()).isTrue();
    }

    private void buy(User user, Ticker ticker, String quantity) {
        orderService.placeOrder(new OrderRequest(ticker.getSymbol(), OrderType.BUY, OrderKind.MARKET,
                new BigDecimal(quantity), null, null), user);
    }

    /** Walks the portfolio through the given daily returns, one trading day each, oldest first. */
    private void walk(User user, double[] daily) {
        List<LocalDate> days = tradingDays(daily.length + 1);
        double value = 1_000_000; // big enough that rounding the stored value to four places is far below the figures
        snapshot(user, value, afternoon(days.get(0)));
        for (int i = 0; i < daily.length; i++) {
            value *= 1 + daily[i];
            snapshot(user, value, afternoon(days.get(i + 1)));
        }
    }

    /** The committed fixture the tail arithmetic is checked against; see TailRiskTest. */
    private static double[] fixtureReturns(int days) {
        return java.util.Arrays.copyOf(TailFixture.returns(), days);
    }

    @Test
    void reportsWhatABadDayCostsOnceThereAreEnoughDays() {
        User user = newUser("10000.00");
        walk(user, fixtureReturns(60));

        RiskResponse.Tail tail = riskService.report(user, null, null).tail();

        assertThat(tail.tailPercent()).isEqualByComparingTo("2.5");
        assertThat(tail.daysUsed()).isEqualTo(60);
        assertThat(tail.observed().expectedShortfall()).isGreaterThan(tail.observed().valueAtRisk());
        assertThat(tail.normal().expectedShortfall()).isGreaterThan(tail.normal().valueAtRisk());
        // Ten days of the same loss, square root of time: a shade over three times a single day.
        assertThat(tail.tenDayShortfall().doubleValue())
                .isCloseTo(tail.observed().expectedShortfall().doubleValue() * Math.sqrt(10), within(0.05));
        // Sixty days cannot settle whether the figure survives days it has not seen.
        assertThat(tail.backtest()).isNull();
        assertThat(tail.backtestDaysNeeded()).isEqualTo(RiskService.TAIL_WINDOW + RiskService.MIN_BACKTEST_DAYS);
    }

    @Test
    void aMonthOfDaysIsNotEnoughToSayAnythingAboutTheTail() {
        User user = newUser("10000.00");
        walk(user, fixtureReturns(30));

        RiskResponse.Tail tail = riskService.report(user, null, null).tail();

        assertThat(tail.daysUsed()).isEqualTo(30);
        assertThat(tail.daysNeeded()).isEqualTo(RiskService.MIN_TAIL_RETURNS);
        assertThat(tail.observed()).isNull(); // "don't know" rather than a figure from one bad afternoon
        assertThat(tail.normal()).isNull();
        assertThat(tail.tenDayShortfall()).isNull();
        assertThat(tail.backtest()).isNull();
    }

    @Test
    void backtestsTheTailFigureOnceThereIsOverAYearOfDays() {
        User user = newUser("10000.00");
        walk(user, fixtureReturns(320));

        RiskResponse.Tail tail = riskService.report(user, null, null).tail();
        RiskResponse.Backtest backtest = tail.backtest();

        assertThat(tail.daysUsed()).isEqualTo(320);
        assertThat(backtest).isNotNull();
        assertThat(backtest.windowDays()).isEqualTo(RiskService.TAIL_WINDOW);
        assertThat(backtest.days()).isEqualTo(320 - RiskService.TAIL_WINDOW);
        assertThat(backtest.expectedBreaches()).isEqualByComparingTo("1.75"); // 2.5% of 70 days
        assertThat(backtest.breaches()).isBetween(0, backtest.days());
        assertThat(backtest.countStatistic()).isNotNull();
        assertThat(backtest.clusterStatistic()).isNotNull();
        // These are fat-tailed days forecast from fat-tailed days, so the forecast should hold up.
        assertThat(backtest.countOk()).isTrue();
        assertThat(backtest.clusterOk()).isTrue();
        assertThat(backtest.shortfallOk()).isTrue();
    }

    @Test
    void rejectsUnknownTickersAndRanges() {
        User user = newUser("1000.00");
        assertThatThrownBy(() -> riskService.report(user, "NOPE123", null)).isInstanceOf(TickerNotFoundException.class);
        assertThatThrownBy(() -> riskService.report(user, null, "2D")).isInstanceOf(InvalidRequestException.class);
    }
}
