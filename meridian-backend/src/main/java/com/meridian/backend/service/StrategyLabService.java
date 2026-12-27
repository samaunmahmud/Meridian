package com.meridian.backend.service;

import com.meridian.backend.dto.LabRequest;
import com.meridian.backend.dto.LabResponse;
import com.meridian.backend.exception.InvalidRequestException;
import com.meridian.backend.exception.TickerNotFoundException;
import com.meridian.backend.exception.TooManyRequestsException;
import com.meridian.backend.market.MarketCalendar;
import com.meridian.backend.model.DailyBar;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.repository.DailyBarRepository;
import com.meridian.backend.repository.TickerRepository;
import com.meridian.backend.service.lab.PatternlessMarket;
import com.meridian.backend.service.lab.Rule;
import com.meridian.backend.service.lab.StrategyLab;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Semaphore;

/**
 * Finds the prices for a strategy lab search, checks they can be believed, and rounds the answer.
 * The arithmetic is all in {@link StrategyLab}.
 */
@Service
public class StrategyLabService {

    /** Ten years of trading days. Older prices are left out: the cost of a search grows with them. */
    static final int MAX_CLOSES = 2520;
    private static final int MAX_UPLOAD = 5000;
    private static final int MAX_COST_BPS = 500;
    private static final int IMPOSSIBLE_MOVE = 100;
    private static final BigDecimal PASS_MARK = new BigDecimal("0.05");
    private static final int CURVE_POINTS = 240;
    private static final int GAP_DAYS = 7;

    /**
     * One search is most of a second of solid arithmetic. Two at a time leaves the rest of the machine
     * for orders and prices, which must never wait behind somebody's experiment.
     */
    private final Semaphore desks = new Semaphore(2);

    private final TickerRepository tickers;
    private final DailyBarRepository bars;
    private final Clock clock;

    public StrategyLabService(TickerRepository tickers, DailyBarRepository bars, Clock clock) {
        this.tickers = tickers;
        this.bars = bars;
        this.clock = clock;
    }

    /** Dates are null when the market is made up. */
    private record Prices(List<LocalDate> dates, double[] closes) {
        LocalDate date(int i) {
            return dates == null ? null : dates.get(i);
        }
    }

    public LabResponse search(LabRequest request) {
        Set<Rule.Family> families = request.families();
        if (families == null || families.isEmpty()) {
            throw new InvalidRequestException("Choose at least one idea to try");
        }
        BigDecimal costBps = request.costBps() == null
                ? FeeService.COMMISSION_RATE.movePointRight(4).stripTrailingZeros() : request.costBps();
        if (costBps.signum() < 0 || costBps.compareTo(BigDecimal.valueOf(MAX_COST_BPS)) > 0) {
            throw new InvalidRequestException("The cost of a trade must be between 0% and 5%");
        }
        int searches = request.searches() == null ? 1 : request.searches();
        if (searches < 1) {
            throw new InvalidRequestException("searches must be at least 1");
        }

        Prices prices = newest(prices(request));
        int days = StrategyLab.countedDays(prices.closes().length, families);
        int tries = Rule.grid(families).size();
        LocalDate to = prices.closes().length == 0 ? null : prices.date(prices.closes().length - 1);
        if (days < StrategyLab.MIN_DAYS) {
            LocalDate from = prices.closes().length == 0 ? null : prices.date(0);
            return new LabResponse(LabResponse.Verdict.NOT_ENOUGH, days, StrategyLab.MIN_DAYS, from, to, tries, costBps,
                    warnings(prices), null, null, null, null, null);
        }

        StrategyLab.Report report;
        if (!desks.tryAcquire()) {
            throw new TooManyRequestsException("The lab is busy with other searches. Try again in a few seconds.", 5);
        }
        try {
            report = StrategyLab.run(prices.closes(), families, costBps.movePointLeft(4).doubleValue(), daysPerYear(prices));
        } finally {
            desks.release();
        }
        return answer(report, prices, to, costBps, searches);
    }

    private Prices prices(LabRequest request) {
        int sources = (request.symbol() == null ? 0 : 1) + (request.prices() == null ? 0 : 1) + (request.seed() == null ? 0 : 1);
        if (sources != 1) {
            throw new InvalidRequestException("Choose one place for the prices to come from");
        }
        if (request.seed() != null) {
            return new Prices(null, PatternlessMarket.closes(request.seed()));
        }
        return request.prices() != null ? uploaded(request.prices()) : recorded(request.symbol());
    }

    private Prices recorded(String symbol) {
        Ticker ticker = tickers.findBySymbol(symbol.toUpperCase()).orElseThrow(() -> new TickerNotFoundException(symbol));
        // Today's bar is still being written, so its close is only the latest price.
        LocalDate today = LocalDate.now(clock.withZone(MarketCalendar.NEW_YORK));
        List<DailyBar> usable = bars.findByTickerIdOrderByTradingDayAsc(ticker.getId()).stream()
                .filter(bar -> bar.getTradingDay().isBefore(today) && bar.getClosePrice().signum() > 0)
                .toList();
        return new Prices(usable.stream().map(DailyBar::getTradingDay).toList(),
                usable.stream().mapToDouble(bar -> bar.getClosePrice().doubleValue()).toArray());
    }

    private static Prices uploaded(List<LabRequest.Close> rows) {
        if (rows.size() > MAX_UPLOAD) {
            throw new InvalidRequestException("That is more than " + MAX_UPLOAD + " days of prices");
        }
        LocalDate before = null;
        double last = 0;
        for (LabRequest.Close row : rows) {
            if (row == null || row.date() == null || row.close() == null || row.close().signum() <= 0
                    || !Double.isFinite(row.close().doubleValue()) || row.close().doubleValue() <= 0) {
                throw new InvalidRequestException("Every row needs a date and a price above zero");
            }
            if (before != null && !row.date().isAfter(before)) {
                throw new InvalidRequestException("The days must be in order, oldest first, with each day once (see " + row.date() + ")");
            }
            double close = row.close().doubleValue();
            if (before != null && (close > last * IMPOSSIBLE_MOVE || close < last / IMPOSSIBLE_MOVE)) {
                throw new InvalidRequestException("The price on " + row.date() + " is over " + IMPOSSIBLE_MOVE
                        + " times different from the day before. Check that row.");
            }
            before = row.date();
            last = close;
        }
        return new Prices(rows.stream().map(LabRequest.Close::date).toList(),
                rows.stream().mapToDouble(row -> row.close().doubleValue()).toArray());
    }

    private static Prices newest(Prices prices) {
        int extra = prices.closes().length - MAX_CLOSES;
        if (extra <= 0) {
            return prices;
        }
        return new Prices(prices.dates() == null ? null : prices.dates().subList(extra, prices.dates().size()),
                Arrays.copyOfRange(prices.closes(), extra, prices.closes().length));
    }

    /** Prices on a Saturday or a Sunday can only come from a market that never closes. */
    private static int daysPerYear(Prices prices) {
        boolean weekends = prices.dates() != null && prices.dates().stream()
                .anyMatch(day -> day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY);
        return weekends ? 365 : RiskMath.TRADING_DAYS;
    }

    /**
     * Two ways a history can be wrong without looking it. A share that splits two for one halves overnight
     * in unadjusted prices, and a rule that happened to be out that day looks like genius.
     */
    private static LabResponse.Warnings warnings(Prices prices) {
        List<LabResponse.Jump> jumps = new ArrayList<>();
        int gaps = 0;
        if (prices.dates() != null) {
            for (int i = 1; i < prices.closes().length; i++) {
                double ratio = prices.closes()[i] / prices.closes()[i - 1];
                if (ratio < 0.55 || ratio > 1.9) {
                    jumps.add(new LabResponse.Jump(prices.date(i), percent(ratio - 1)));
                }
                gaps += ChronoUnit.DAYS.between(prices.date(i - 1), prices.date(i)) > GAP_DAYS ? 1 : 0;
            }
        }
        return new LabResponse.Warnings(jumps, gaps);
    }

    private static LabResponse answer(StrategyLab.Report report, Prices prices, LocalDate to, BigDecimal costBps, int searches) {
        StrategyLab.Score best = report.scores().get(report.best());
        StrategyLab.Luck luck = report.luck();
        BigDecimal bar = PASS_MARK.divide(BigDecimal.valueOf(searches), 4, RoundingMode.DOWN);
        BigDecimal pValue = BigDecimal.valueOf(luck.pValue()).setScale(3, RoundingMode.HALF_UP);

        List<LabResponse.Try> tries = new ArrayList<>();
        for (int i = 0; i < luck.yours().length; i++) {
            tries.add(new LabResponse.Try(i + 1, two(luck.yours()[i]), two(luck.shuffled()[i])));
        }
        StrategyLab.Overfit overfit = report.overfit();
        StrategyLab.HoldOut holdOut = report.holdOut();
        int first = report.firstDay();

        return new LabResponse(pValue.compareTo(bar) <= 0 ? LabResponse.Verdict.PATTERN : LabResponse.Verdict.LUCK,
                report.days(), StrategyLab.MIN_DAYS, prices.date(first), to, report.rules().size(), costBps, warnings(prices),
                new LabResponse.Best(setting(report.rules().get(report.best())), two(best.sharpe()), percent(best.growth() - 1),
                        percent(best.exposure()), best.trades()),
                new LabResponse.Hold(two(report.hold().sharpe()), percent(report.hold().growth() - 1)),
                new LabResponse.Luck(pValue, bar, searches, StrategyLab.SHUFFLES, two(luck.typicalBest()),
                        two(luck.unusualBest()), tries),
                new LabResponse.Overfit(percent(overfit.probability()), percent(overfit.lossShare()),
                        two(overfit.medianLearning()), two(overfit.medianAfter()), overfit.splits()),
                new LabResponse.HoldOut(setting(report.rules().get(holdOut.winner())), prices.date(first + holdOut.splitAt()),
                        holdOut.splitAt(), two(holdOut.learning()), two(holdOut.after()), two(holdOut.holdAfter()),
                        curve(holdOut, prices, first)));
    }

    /** Few enough points to draw, always with the two ends and the day the rule was picked. */
    private static List<LabResponse.Point> curve(StrategyLab.HoldOut holdOut, Prices prices, int first) {
        int last = holdOut.growth().length - 1;
        int step = Math.max(1, (int) Math.ceil(last / (double) CURVE_POINTS));
        List<LabResponse.Point> points = new ArrayList<>();
        for (int day = 0; day <= last; day++) {
            if (day % step == 0 || day == last || day == holdOut.splitAt()) {
                points.add(new LabResponse.Point(day, prices.date(first + day), percent(holdOut.growth()[day] - 1),
                        percent(holdOut.holdGrowth()[day] - 1)));
            }
        }
        return points;
    }

    private static LabResponse.Setting setting(Rule rule) {
        return new LabResponse.Setting(rule.family(), rule.first(), rule.second(), BigDecimal.valueOf(rule.level()));
    }

    private static BigDecimal percent(double fraction) {
        return two(fraction * 100);
    }

    private static BigDecimal two(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
    }
}
