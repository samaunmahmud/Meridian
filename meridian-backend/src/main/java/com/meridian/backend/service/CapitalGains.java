package com.meridian.backend.service;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/**
 * Works out the gain on each sale of one stock or coin by the UK's share matching rules. A sale is matched with
 * shares bought on the same day, then with shares bought in the 30 days after it (the earlier sale first), then with
 * the "Section 104" pool, where every share has the average cost. Amounts are in pounds.
 *
 * Rules: HMRC helpsheet HS284 and manual page CG51560; for coins CRYPTO22250. Only arithmetic, no database.
 */
final class CapitalGains {

    static final int BUY_BACK_DAYS = 30;

    enum Rule { SAME_DAY, THIRTY_DAYS, POOL }

    /** One filled order: `value` without the commission, which adds to a purchase's cost and comes off a sale. */
    record Trade(boolean buy, LocalDate date, BigDecimal quantity, BigDecimal value, BigDecimal fee) {
    }

    /** Shares a sale was matched with. `boughtOn` is null for the pool, which mixes purchases. */
    record Match(Rule rule, LocalDate boughtOn, BigDecimal quantity, BigDecimal cost) {
    }

    /** Everything sold on one day, which the rules treat as a single sale. */
    record Disposal(LocalDate date, BigDecimal quantity, BigDecimal proceeds, BigDecimal fee, List<Match> matches) {

        // Adds up the rounded parts, so the figures shown for a sale always add up to its total.
        BigDecimal costs() {
            return matches.stream().map(m -> pence(m.cost())).reduce(pence(fee), BigDecimal::add);
        }

        BigDecimal gain() {
            return pence(proceeds).subtract(costs());
        }
    }

    record Result(List<Disposal> disposals, BigDecimal poolQuantity, BigDecimal poolCost) {
    }

    private static final class Day {
        BigDecimal bought = BigDecimal.ZERO;
        BigDecimal boughtCost = BigDecimal.ZERO;
        BigDecimal boughtLeft = BigDecimal.ZERO; // not matched with a sale yet
        BigDecimal sold = BigDecimal.ZERO;
        BigDecimal proceeds = BigDecimal.ZERO;
        BigDecimal saleFee = BigDecimal.ZERO;
        BigDecimal soldLeft = BigDecimal.ZERO;
        final List<Match> matches = new ArrayList<>();

        BigDecimal costOf(BigDecimal quantity) {
            return boughtCost.multiply(quantity).divide(bought, MathContext.DECIMAL128);
        }
    }

    private CapitalGains() {
    }

    static Result of(List<Trade> trades) {
        TreeMap<LocalDate, Day> days = new TreeMap<>();
        for (Trade t : trades) {
            Day day = days.computeIfAbsent(t.date(), d -> new Day());
            if (t.buy()) {
                day.bought = day.bought.add(t.quantity());
                day.boughtCost = day.boughtCost.add(t.value()).add(t.fee());
                day.boughtLeft = day.bought;
            } else {
                day.sold = day.sold.add(t.quantity());
                day.proceeds = day.proceeds.add(t.value());
                day.saleFee = day.saleFee.add(t.fee());
                day.soldLeft = day.sold;
            }
        }

        // Same-day matches come first everywhere: a purchase can only go to an earlier sale if its own day's sales leave some.
        days.forEach((date, day) -> match(day, day, date, Rule.SAME_DAY));
        days.forEach((date, day) -> days.subMap(date, false, date.plusDays(BUY_BACK_DAYS), true)
                .forEach((later, purchase) -> match(day, purchase, later, Rule.THIRTY_DAYS)));

        BigDecimal poolQuantity = BigDecimal.ZERO;
        BigDecimal poolCost = BigDecimal.ZERO;
        List<Disposal> disposals = new ArrayList<>();
        for (var entry : days.entrySet()) {
            Day day = entry.getValue();
            if (day.boughtLeft.signum() > 0) {
                poolQuantity = poolQuantity.add(day.boughtLeft);
                poolCost = poolCost.add(day.costOf(day.boughtLeft));
            }
            if (day.soldLeft.signum() > 0) {
                if (day.soldLeft.compareTo(poolQuantity) > 0) {
                    throw new IllegalStateException("Sold more on " + entry.getKey() + " than was ever bought");
                }
                // Selling the last share takes all of the cost, so no fraction of a penny is left behind.
                BigDecimal cost = day.soldLeft.compareTo(poolQuantity) == 0 ? poolCost
                        : poolCost.multiply(day.soldLeft).divide(poolQuantity, MathContext.DECIMAL128);
                day.matches.add(new Match(Rule.POOL, null, day.soldLeft, cost));
                poolQuantity = poolQuantity.subtract(day.soldLeft);
                poolCost = poolCost.subtract(cost);
            }
            if (day.sold.signum() > 0) {
                disposals.add(new Disposal(entry.getKey(), day.sold, day.proceeds, day.saleFee, List.copyOf(day.matches)));
            }
        }
        return new Result(List.copyOf(disposals), poolQuantity, poolCost);
    }

    private static void match(Day sale, Day purchase, LocalDate boughtOn, Rule rule) {
        BigDecimal quantity = sale.soldLeft.min(purchase.boughtLeft);
        if (quantity.signum() <= 0) return;
        sale.matches.add(new Match(rule, boughtOn, quantity, purchase.costOf(quantity)));
        sale.soldLeft = sale.soldLeft.subtract(quantity);
        purchase.boughtLeft = purchase.boughtLeft.subtract(quantity);
    }

    static BigDecimal pence(BigDecimal pounds) {
        return pounds.setScale(2, RoundingMode.HALF_UP);
    }
}
