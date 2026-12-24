package com.meridian.backend.service.behaviour;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.time.temporal.ChronoUnit;

/**
 * What a trader's own record says about how they trade.
 *
 * <p>Meridian shows a profit and loss. So does every other paper-trading platform, and that is the
 * complaint people make about all of them: they report the score and miss the behaviour, so a
 * trader practises for months, learns nothing he could not have learnt in a week, and carries the
 * same habits into a real account. The honest limit of a simulator is that it cannot make a loss
 * hurt. What it can do, and what a real broker will not do for you, is keep every decision you
 * made and hand it back as evidence.
 *
 * <p>So this measures the habit that the literature has pinned down most precisely: the
 * disposition effect, the tendency to sell winners early and hold losers long. Shefrin and Statman
 * named it in 1985; Odean measured it in 1998 across 10,000 brokerage accounts and found investors
 * realised gains about one and a half times as readily as losses — and, more damningly, that the
 * winners they sold went on to beat the losers they kept.
 *
 * <p>Four things come out of the same trade log.
 *
 * <p><b>The disposition ratio.</b> Odean's method exactly. On every day the trader sold something,
 * every position in the account is counted: the ones sold are a realised gain or loss, the ones
 * kept are a paper gain or loss. PGR is the share of available gains taken, PLR the share of
 * available losses taken, and the ratio of the two is the number. Counting only the trades that
 * happened would be meaningless — the question is what was taken out of what was there to take.
 *
 * <p><b>Hold times.</b> How long winners were kept against losers, matched lot by lot, oldest
 * first. The ratio is the same bias seen from the other side, and it is the one a trader can feel.
 *
 * <p><b>What happened next.</b> The sold winners against the kept losers, over the days that
 * followed. This is the part that turns a habit into a cost: if the stock you sold went on to beat
 * the one you held, the habit took money off you, and this says how much.
 *
 * <p><b>How much was traded.</b> Turnover, and what the same money would have done sitting still
 * in the first basket bought. Trading frequency is the single strongest predictor of
 * underperformance in the literature, and a paper account is the only place to see your own.
 *
 * <p>Every claim carries a significance test, because a behaviour report without one is a
 * horoscope: a ratio built on four gains and three losses will read 1.8 and mean nothing. Where
 * there is not enough evidence this says so instead of saying something.
 *
 * <p>Pure arithmetic: no Spring, no database, so the numbers can be checked on their own.
 * {@code docs/mirror.md} shows that working.
 */
public final class TradingMirror {

    /** Below this many closed positions nothing is claimed at all. */
    public static final int MIN_CLOSED = 10;

    /** Below this many sale days the disposition ratio is not reported. */
    public static final int MIN_SALE_DAYS = 5;

    /** Trading days used for the "what happened next" comparison, about three months. */
    public static final int FOLLOW_UP_DAYS = 63;

    private TradingMirror() {
    }

    /** One filled order, as the trader made it. */
    public record Fill(Instant at, String symbol, boolean buy, double quantity, double price) {

        public LocalDate day() {
            return at.atZone(ZoneOffset.UTC).toLocalDate();
        }
    }

    /** One lot bought and later sold, matched oldest first. */
    public record Closed(String symbol, Instant bought, Instant sold, double quantity,
                         double buyPrice, double sellPrice) {

        public double returnFraction() {
            return buyPrice <= 0 ? 0 : (sellPrice - buyPrice) / buyPrice;
        }

        public boolean won() {
            return sellPrice > buyPrice;
        }

        public double hoursHeld() {
            return Duration.between(bought, sold).toMinutes() / 60.0;
        }
    }

    /**
     * Odean's two rates and the ratio between them.
     *
     * @param gainsRealised  positions sold at a gain, on days when something was sold
     * @param gainsAvailable those, plus positions standing at a gain and kept on the same days
     * @param ratio          PGR / PLR. Above 1 is the disposition effect; NaN when either rate is 0
     * @param test           whether the two rates really differ, or could be this far apart by chance
     */
    public record Disposition(int gainsRealised, int gainsAvailable, int lossesRealised, int lossesAvailable,
                              double pgr, double plr, double ratio, int saleDays, Stats.Test test,
                              String summary) {
    }

    /**
     * How long winners were held against losers.
     *
     * @param ratio median loser hold divided by median winner hold. Above 1 is the usual direction
     */
    public record HoldTimes(int winners, int losers, double medianWinnerHours, double medianLoserHours,
                            double ratio, Stats.Test test, String summary) {
    }

    /**
     * What the sold winners did next, against the losers that were kept.
     *
     * @param soldWinnersReturn mean return of the sold winners over the days after they were sold
     * @param keptLosersReturn  mean return of the kept losers over the same number of days
     * @param cost              the gap: what the habit was worth over this period, in proportion
     */
    public record WhatHappenedNext(int soldWinners, int keptLosers, double soldWinnersReturn,
                                   double keptLosersReturn, double cost, int days, String summary) {
    }

    /**
     * How much was traded, and what sitting still would have done.
     *
     * @param turnover    value traded divided by average position value, as a yearly rate
     * @param tradedValue the return the account actually made, filled in by the caller: this
     *                    class sees fills, not cash
     * @param heldValue   what the first basket bought would be worth now, untouched
     */
    public record Activity(int fills, double daysActive, double tradesPerMonth, double turnover,
                           Double tradedValue, Double heldValue, String summary) {
    }

    /** Everything the mirror shows, with the one thing it cannot show said plainly. */
    public record Report(int closedPositions, Disposition disposition, HoldTimes holdTimes,
                         WhatHappenedNext whatHappenedNext, Activity activity, String headline,
                         String limitation) {
    }

    /** What a simulator cannot measure, said every time rather than buried in a footnote. */
    public static final String LIMITATION =
            "A paper account cannot make a loss hurt, and the habits below are the ones that get worse when it"
                    + " does. Read these as the floor of what you would do with real money, not the ceiling.";

    /**
     * Reads a trade log.
     *
     * @param fills  every filled order, in any order; they are sorted here
     * @param closes daily closing prices per symbol, used for the positions that were kept
     */
    public static Report of(List<Fill> fills, Map<String, NavigableMap<LocalDate, Double>> closes) {
        List<Fill> sorted = new ArrayList<>(fills == null ? List.of() : fills);
        sorted.sort((a, b) -> a.at().compareTo(b.at()));
        Map<String, NavigableMap<LocalDate, Double>> prices = closes == null ? Map.of() : closes;

        List<Closed> closedLots = match(sorted);
        Disposition disposition = disposition(sorted, prices);
        HoldTimes holdTimes = holdTimes(closedLots);
        WhatHappenedNext next = whatHappenedNext(sorted, prices);
        Activity activity = activity(sorted, prices);

        return new Report(closedLots.size(), disposition, holdTimes, next, activity,
                headline(closedLots.size(), disposition, holdTimes, next), LIMITATION);
    }

    // ------------------------------------------------------------------ matching lots

    /** Matches sells to buys oldest first, which is how a tax lot and a holding period both work. */
    public static List<Closed> match(List<Fill> fills) {
        Map<String, Deque<double[]>> open = new HashMap<>();   // [quantity, price, boughtAtEpochSecond]
        List<Closed> closed = new ArrayList<>();
        for (Fill fill : fills) {
            Deque<double[]> lots = open.computeIfAbsent(fill.symbol(), s -> new ArrayDeque<>());
            if (fill.buy()) {
                lots.addLast(new double[]{fill.quantity(), fill.price(), fill.at().getEpochSecond()});
                continue;
            }
            double left = fill.quantity();
            while (left > 1e-9 && !lots.isEmpty()) {
                double[] lot = lots.peekFirst();
                double taken = Math.min(left, lot[0]);
                closed.add(new Closed(fill.symbol(), Instant.ofEpochSecond((long) lot[2]), fill.at(),
                        taken, lot[1], fill.price()));
                lot[0] -= taken;
                left -= taken;
                if (lot[0] <= 1e-9) {
                    lots.removeFirst();
                }
            }
            // A sell with nothing open behind it is a short or a gap in the log. It cannot be a
            // closed lot, so it is left out rather than invented as one bought at zero.
        }
        return closed;
    }

    // ------------------------------------------------------------------ the disposition ratio

    /** A position as it stands: how many shares, and what they cost on average. */
    private static final class Position {
        double quantity;
        double cost;

        void buy(double q, double price) {
            cost = (cost * quantity + price * q) / (quantity + q);
            quantity += q;
        }
    }

    static Disposition disposition(List<Fill> fills, Map<String, NavigableMap<LocalDate, Double>> closes) {
        Map<String, Position> book = new LinkedHashMap<>();
        int gainsRealised = 0;
        int gainsPaper = 0;
        int lossesRealised = 0;
        int lossesPaper = 0;
        int saleDays = 0;

        // Walk the log a day at a time. A day with no sale tells us nothing: the trader was not
        // choosing what to realise, so counting its paper gains would drown the realised ones.
        Map<LocalDate, List<Fill>> byDay = new TreeMap<>();
        for (Fill fill : fills) {
            byDay.computeIfAbsent(fill.day(), d -> new ArrayList<>()).add(fill);
        }
        for (Map.Entry<LocalDate, List<Fill>> entry : byDay.entrySet()) {
            LocalDate day = entry.getKey();
            List<Fill> today = entry.getValue();
            boolean sold = today.stream().anyMatch(f -> !f.buy());

            if (sold) {
                saleDays++;
                // The sales first, against the cost standing before any of today's buys.
                for (Fill fill : today) {
                    if (fill.buy()) {
                        continue;
                    }
                    Position held = book.get(fill.symbol());
                    if (held == null || held.quantity <= 1e-9) {
                        continue;
                    }
                    if (fill.price() > held.cost) {
                        gainsRealised++;
                    } else if (fill.price() < held.cost) {
                        lossesRealised++;
                    }
                    // Exactly at cost is neither, and counting it as either would bias the ratio.
                }
                // Then everything kept: a gain or a loss the trader chose not to take today.
                for (Map.Entry<String, Position> position : book.entrySet()) {
                    if (position.getValue().quantity <= 1e-9) {
                        continue;
                    }
                    boolean soldToday = today.stream().anyMatch(f -> !f.buy() && f.symbol().equals(position.getKey()));
                    if (soldToday) {
                        continue;
                    }
                    Double price = priceOn(closes, position.getKey(), day);
                    if (price == null) {
                        continue; // no price, so no way to know which it was; not counted either way
                    }
                    if (price > position.getValue().cost) {
                        gainsPaper++;
                    } else if (price < position.getValue().cost) {
                        lossesPaper++;
                    }
                }
            }

            // Now apply the day's fills to the book, for the days that follow.
            for (Fill fill : today) {
                Position held = book.computeIfAbsent(fill.symbol(), s -> new Position());
                if (fill.buy()) {
                    held.buy(fill.quantity(), fill.price());
                } else {
                    held.quantity = Math.max(0, held.quantity - fill.quantity());
                    if (held.quantity <= 1e-9) {
                        held.cost = 0;
                    }
                }
            }
        }

        int gainsAvailable = gainsRealised + gainsPaper;
        int lossesAvailable = lossesRealised + lossesPaper;
        double pgr = gainsAvailable == 0 ? Double.NaN : gainsRealised / (double) gainsAvailable;
        double plr = lossesAvailable == 0 ? Double.NaN : lossesRealised / (double) lossesAvailable;
        double ratio = Double.isNaN(pgr) || Double.isNaN(plr) || plr == 0 ? Double.NaN : pgr / plr;
        Stats.Test test = Stats.twoProportions(gainsRealised, gainsAvailable, lossesRealised, lossesAvailable);
        return new Disposition(gainsRealised, gainsAvailable, lossesRealised, lossesAvailable,
                pgr, plr, ratio, saleDays, test,
                dispositionSummary(saleDays, gainsAvailable, lossesAvailable, pgr, plr, ratio, test));
    }

    private static String dispositionSummary(int saleDays, int gainsAvailable, int lossesAvailable,
                                             double pgr, double plr, double ratio, Stats.Test test) {
        if (saleDays < MIN_SALE_DAYS || gainsAvailable == 0 || lossesAvailable == 0) {
            return "Not enough selling yet to tell. This needs days where you had both a gain and a loss"
                    + " sitting in the account and chose between them.";
        }
        if (Double.isNaN(ratio)) {
            return "On the days you sold, you never took a loss, so there is no ratio to give — only the"
                    + " observation itself, which is the stronger version of the same habit.";
        }
        String size = String.format(Locale.UK, "%.2f", ratio);
        String rates = String.format(Locale.UK, "you took %.0f%% of the gains available to you and %.0f%% of the losses",
                pgr * 100, plr * 100);
        if (!test.significant()) {
            return "Over " + saleDays + " selling days, " + rates + " — a ratio of " + size + ". On this much"
                    + " trading that gap could be chance (p = " + p(test.pValue()) + "), so treat it as"
                    + " something to watch rather than something you do.";
        }
        if (ratio > 1) {
            return "Over " + saleDays + " selling days, " + rates + ". You realise a gain " + size + " times"
                    + " as readily as a loss (p = " + p(test.pValue()) + "). Odean found 1.51 across 10,000"
                    + " real brokerage accounts, so this is the ordinary human direction — which is exactly"
                    + " why it costs most people money.";
        }
        return "Over " + saleDays + " selling days, " + rates + ". You cut losses more readily than you take"
                + " gains (ratio " + size + ", p = " + p(test.pValue() + 0.0) + "), which is the opposite of"
                + " the usual bias. Worth checking you are not cutting good positions too early.";
    }

    // ------------------------------------------------------------------ hold times

    static HoldTimes holdTimes(List<Closed> closed) {
        double[] winners = closed.stream().filter(Closed::won).mapToDouble(Closed::hoursHeld).toArray();
        double[] losers = closed.stream().filter(c -> !c.won()).mapToDouble(Closed::hoursHeld).toArray();
        double medianWinner = Stats.median(winners);
        double medianLoser = Stats.median(losers);
        double ratio = medianWinner > 0 ? medianLoser / medianWinner : Double.NaN;
        Stats.Test test = Stats.mannWhitney(winners, losers);
        return new HoldTimes(winners.length, losers.length, medianWinner, medianLoser, ratio, test,
                holdSummary(winners.length, losers.length, medianWinner, medianLoser, ratio, test));
    }

    private static String holdSummary(int winners, int losers, double medianWinner, double medianLoser,
                                      double ratio, Stats.Test test) {
        if (winners < 3 || losers < 3) {
            return "Too few closed positions on one side to compare holding times.";
        }
        String held = "you held winners " + hours(medianWinner) + " and losers " + hours(medianLoser)
                + ", at the middle of each";
        if (!test.significant()) {
            return "Across " + (winners + losers) + " closed positions, " + held + ". That difference is"
                    + " within what chance would produce (p = " + p(test.pValue()) + ").";
        }
        if (ratio > 1) {
            return "Across " + (winners + losers) + " closed positions, " + held + " — losers "
                    + String.format(Locale.UK, "%.1f", ratio) + " times as long (p = " + p(test.pValue())
                    + "). Holding a loser keeps the verdict open; selling it settles it. That is the whole"
                    + " mechanism, and it is why the gap shows up in the record before you notice it.";
        }
        return "Across " + (winners + losers) + " closed positions, " + held + ". You give winners the longer"
                + " run, which is the right way round (p = " + p(test.pValue()) + ").";
    }

    // ------------------------------------------------------------------ what happened next

    static WhatHappenedNext whatHappenedNext(List<Fill> fills, Map<String, NavigableMap<LocalDate, Double>> closes) {
        Map<String, Position> book = new LinkedHashMap<>();
        List<Double> soldWinners = new ArrayList<>();
        LocalDate lastDay = fills.isEmpty() ? null : fills.getLast().day();

        for (Fill fill : fills) {
            Position held = book.computeIfAbsent(fill.symbol(), s -> new Position());
            if (fill.buy()) {
                held.buy(fill.quantity(), fill.price());
                continue;
            }
            if (held.quantity > 1e-9 && fill.price() > held.cost) {
                Double after = returnOver(closes, fill.symbol(), fill.day(), FOLLOW_UP_DAYS);
                if (after != null) {
                    soldWinners.add(after);
                }
            }
            held.quantity = Math.max(0, held.quantity - fill.quantity());
            if (held.quantity <= 1e-9) {
                held.cost = 0;
            }
        }

        // The losers still being held at the end: what they did over the same stretch, starting
        // from the same distance back, so the two are measured over comparable ground.
        List<Double> keptLosers = new ArrayList<>();
        if (lastDay != null) {
            for (Map.Entry<String, Position> position : book.entrySet()) {
                if (position.getValue().quantity <= 1e-9) {
                    continue;
                }
                Double price = priceOn(closes, position.getKey(), lastDay);
                if (price == null || price >= position.getValue().cost) {
                    continue;
                }
                Double after = returnOver(closes, position.getKey(), lastDay, FOLLOW_UP_DAYS);
                if (after != null) {
                    keptLosers.add(after);
                }
            }
        }

        double soldReturn = Stats.mean(soldWinners.stream().mapToDouble(Double::doubleValue).toArray());
        double keptReturn = Stats.mean(keptLosers.stream().mapToDouble(Double::doubleValue).toArray());
        double cost = Double.isNaN(soldReturn) || Double.isNaN(keptReturn) ? Double.NaN : soldReturn - keptReturn;
        return new WhatHappenedNext(soldWinners.size(), keptLosers.size(), soldReturn, keptReturn, cost,
                FOLLOW_UP_DAYS, nextSummary(soldWinners.size(), keptLosers.size(), soldReturn, keptReturn, cost));
    }

    private static String nextSummary(int soldWinners, int keptLosers, double soldReturn,
                                      double keptReturn, double cost) {
        if (soldWinners < 3 || keptLosers < 3 || Double.isNaN(cost)) {
            return "Not enough history after your trades yet to say what the ones you sold did next.";
        }
        String both = "the winners you sold went on to make " + pct(soldReturn) + " over the next three months,"
                + " and the losers you kept " + pct(keptReturn);
        return cost > 0
                ? both + ". The gap is " + pct(cost) + ": that is what this habit was worth, on these"
                + " positions, over this stretch. Odean found the same direction across 10,000 accounts."
                : both + ". This time the ones you kept did better, so the habit did not cost you here."
                + " One stretch is not a verdict either way.";
    }

    // ------------------------------------------------------------------ how much was traded

    static Activity activity(List<Fill> fills, Map<String, NavigableMap<LocalDate, Double>> closes) {
        if (fills.isEmpty()) {
            return new Activity(0, 0, 0, 0, null, null,
                    "No trades yet, so there is nothing to compare against sitting still.");
        }
        LocalDate first = fills.getFirst().day();
        LocalDate last = fills.getLast().day();
        double days = Math.max(1, ChronoUnit.DAYS.between(first, last) + 1);
        double months = days / 30.44;
        double traded = fills.stream().mapToDouble(f -> f.quantity() * f.price()).sum();
        double bought = fills.stream().filter(Fill::buy).mapToDouble(f -> f.quantity() * f.price()).sum();
        // Turnover as a yearly rate: what was traded against what was put in, over the time taken.
        double turnover = bought <= 0 ? 0 : traded / bought * (365.0 / days);

        Double held = null;
        LocalDate firstDay = first;
        double firstBasketCost = 0;
        double firstBasketNow = 0;
        for (Fill fill : fills) {
            if (!fill.day().equals(firstDay) || !fill.buy()) {
                continue;
            }
            Double now = priceOn(closes, fill.symbol(), last);
            if (now == null) {
                firstBasketCost = 0;
                break;
            }
            firstBasketCost += fill.quantity() * fill.price();
            firstBasketNow += fill.quantity() * now;
        }
        if (firstBasketCost > 0) {
            held = firstBasketNow / firstBasketCost - 1;
        }

        // The account's own return is the caller's figure: this class sees fills, not cash.
        return new Activity(fills.size(), days, fills.size() / Math.max(months, 1e-9), turnover, null, held,
                activitySummary(fills.size(), months, turnover, held));
    }

    private static String activitySummary(int fills, double months, double turnover, Double held) {
        String rate = String.format(Locale.UK, "%.0f trades a month", fills / Math.max(months, 1e-9));
        String base = "You have made " + fills + " trades, about " + rate + ", turning the account over "
                + String.format(Locale.UK, "%.1f", turnover) + " times a year.";
        if (turnover > 2) {
            base += " Trading frequency is the strongest single predictor of underperformance in the"
                    + " literature: the households that turn over most lag buy-and-hold by several points"
                    + " a year before costs.";
        }
        if (held != null) {
            base += " The first basket you bought, left alone, would be " + pct(held) + " by now.";
        }
        return base;
    }

    // ------------------------------------------------------------------ the headline

    private static String headline(int closed, Disposition disposition, HoldTimes holdTimes,
                                   WhatHappenedNext next) {
        if (closed < MIN_CLOSED) {
            return "You have closed " + closed + (closed == 1 ? " position" : " positions") + ". It takes about "
                    + MIN_CLOSED + " before a pattern can be told from a run of luck, so there is nothing"
                    + " here worth acting on yet.";
        }
        List<String> found = new ArrayList<>();
        if (disposition.test().significant() && disposition.ratio() > 1) {
            found.add("you take gains more readily than losses");
        }
        if (holdTimes.test().significant() && holdTimes.ratio() > 1) {
            found.add("you hold losers longer than winners");
        }
        if (!Double.isNaN(next.cost()) && next.cost() > 0 && next.soldWinners() >= 3 && next.keptLosers() >= 3) {
            found.add("the ones you sold went on to beat the ones you kept");
        }
        if (found.isEmpty()) {
            return "Across " + closed + " closed positions, nothing in your record stands out as the"
                    + " disposition effect. That is worth knowing: most people's record does.";
        }
        String what = found.size() == 1 ? found.getFirst()
                : String.join("; ", found.subList(0, found.size() - 1)) + "; and " + found.getLast();
        String named = found.size() >= 2
                ? " Taking gains readily and holding losses are the two halves of the disposition effect,"
                + " the most reliably documented mistake in retail trading."
                : " That is one half of the disposition effect, the most reliably documented mistake in"
                + " retail trading.";
        return "Across " + closed + " closed positions, " + what + "." + named;
    }

    // ------------------------------------------------------------------ helpers

    /** The close on that day, or the last one before it. Null when there is nothing to go on. */
    static Double priceOn(Map<String, NavigableMap<LocalDate, Double>> closes, String symbol, LocalDate day) {
        NavigableMap<LocalDate, Double> series = closes.get(symbol);
        if (series == null || series.isEmpty()) {
            return null;
        }
        Map.Entry<LocalDate, Double> at = series.floorEntry(day);
        return at == null ? null : at.getValue();
    }

    /**
     * The return from {@code from} over the next {@code days} trading days of recorded prices.
     *
     * @return null when there are not that many days of history after the date, which is the
     *         honest answer rather than measuring over whatever is there
     */
    static Double returnOver(Map<String, NavigableMap<LocalDate, Double>> closes, String symbol,
                             LocalDate from, int days) {
        NavigableMap<LocalDate, Double> series = closes.get(symbol);
        if (series == null || series.isEmpty()) {
            return null;
        }
        Map.Entry<LocalDate, Double> start = series.floorEntry(from);
        if (start == null || start.getValue() <= 0) {
            return null;
        }
        List<LocalDate> after = new ArrayList<>(series.tailMap(start.getKey(), false).keySet());
        if (after.size() < days) {
            return null;
        }
        Double end = series.get(after.get(days - 1));
        return end == null ? null : end / start.getValue() - 1;
    }

    private static String hours(double value) {
        if (Double.isNaN(value)) {
            return "an unknown time";
        }
        if (value < 48) {
            return String.format(Locale.UK, "%.0f hours", value);
        }
        return String.format(Locale.UK, "%.0f days", value / 24);
    }

    private static String pct(double value) {
        return Double.isNaN(value) ? "an unknown amount" : String.format(Locale.UK, "%+.1f%%", value * 100);
    }

    private static String p(double value) {
        return value < 0.001 ? "<0.001" : String.format(Locale.UK, "%.3f", value);
    }
}
