package com.meridian.backend.settlement;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Replays a trade history the way a cash brokerage account would, and says what the cash in it is really worth
 * today: how much has settled, how much is still on its way, and where the account broke the rules that govern
 * spending money it has not received yet.
 *
 * <p>Two things come out of the replay.
 *
 * <p><b>Settled and unsettled cash.</b> A sale's proceeds arrive on its settlement date, not on its fill. Until
 * then they are an incoming receivable. A broker will usually let you buy against them, but the cash backing
 * that purchase does not exist yet, and that is what makes the next rule bite.
 *
 * <p><b>Good faith violations.</b> Buy with unsettled proceeds and then sell the position before those proceeds
 * settle, and you have sold something you never paid for: the account closed the trade on money that had not
 * arrived. Brokers call this a good faith violation. E*TRADE's description of the rule — a position "opened with
 * unsettled funds" and closed "before the funds used to make the opening trade have settled" — is the one modelled
 * here, along with its consequence: violations sit on the account for a rolling twelve months, and the third one
 * restricts the account to settled cash for ninety days, meaning every opening trade must be paid for with cash
 * already in hand.
 *
 * <p>The replay funds each buy from settled cash first and only then from the incoming proceeds, earliest
 * settlement date first, which is the order that does an account the most good. Shares are matched first in,
 * first out, so a sale consumes the oldest lots, and a lot carries the date the money that bought it settles.
 * Selling a lot before that date is the violation.
 *
 * <p>This is a read of a history, not a gate on trading. It computes; it does not block an order, and Meridian
 * still fills and pays instantly. The point is to tell a trader what a real account would have made of the same
 * sequence — which is the difference between a paper account that teaches something and one that flatters.
 *
 * <p>Deliberately not modelled, because the account does not have the information to do it honestly: free-riding
 * (buying with money that was never there at all, which cannot happen here — Meridian rejects an order it cannot
 * fund), cash liquidation violations, and margin. Those need a credit relationship Meridian does not have.
 */
public final class CashLedger {

    /** Violations stay on the account for a rolling twelve months. */
    public static final int VIOLATION_WINDOW_MONTHS = 12;

    /** The third violation inside that window restricts the account to settled cash for ninety days. */
    public static final int VIOLATIONS_BEFORE_RESTRICTION = 3;

    /** How long that restriction lasts. */
    public static final int RESTRICTION_DAYS = 90;

    private static final int SCALE = 4;

    private CashLedger() {
    }

    /**
     * One filled trade, reduced to what settlement cares about. Amount is always positive: the cash paid on a
     * buy, or the cash received on a sell, in {@code currency}.
     */
    public record Fill(long orderId, String symbol, boolean buy, BigDecimal quantity, BigDecimal amount,
                       String currency, LocalDate tradeDate, LocalDate settlementDate) {
    }

    /**
     * A cash movement that is not a trade: a deposit, a withdrawal, a dividend, a fee, a currency conversion.
     * Settled the moment it happens -- none of these is anybody's unsettled proceeds -- and signed, so a
     * withdrawal is negative.
     */
    public record Movement(LocalDate date, String currency, BigDecimal amount) {
    }

    /** Money from a sale that has not arrived yet. */
    public record Pending(long orderId, String symbol, BigDecimal amount, String currency, LocalDate tradeDate,
                          LocalDate settlementDate) {
    }

    /**
     * A sale that closed a position bought with money that had not arrived.
     *
     * @param fundsSettleOn the date the money behind the opening trade settled: selling on or after it would
     *                      have been fine
     * @param unsettledUsed how much of the opening trade was paid for with money still on its way
     */
    public record Violation(long sellOrderId, long buyOrderId, String symbol, String currency,
                            LocalDate tradeDate, LocalDate fundsSettleOn, BigDecimal unsettledUsed) {
    }

    /**
     * What the replay found.
     *
     * @param settled     cash whose settlement date has passed, by currency
     * @param unsettled   cash still on its way, by currency
     * @param pending     every receivable still outstanding, earliest settlement first
     * @param violations  every good faith violation in the history, oldest first
     * @param restrictedUntil the day a settled-cash restriction lifts, or null when the account is not restricted
     */
    public record Report(Map<String, BigDecimal> settled, Map<String, BigDecimal> unsettled, List<Pending> pending,
                         List<Violation> violations, LocalDate restrictedUntil) {

        /** Violations inside the rolling window ending on {@code asOf}. */
        public List<Violation> violationsInWindow(LocalDate asOf) {
            LocalDate from = asOf.minusMonths(VIOLATION_WINDOW_MONTHS);
            return violations.stream().filter(v -> v.tradeDate().isAfter(from)).toList();
        }
    }

    // A parcel of shares, and the date the money that bought it settles.
    private static final class Lot {
        final long buyOrderId;
        BigDecimal quantity;
        final LocalDate fundsSettleOn;
        final BigDecimal unsettledUsed;

        Lot(long buyOrderId, BigDecimal quantity, LocalDate fundsSettleOn, BigDecimal unsettledUsed) {
            this.buyOrderId = buyOrderId;
            this.quantity = quantity;
            this.fundsSettleOn = fundsSettleOn;
            this.unsettledUsed = unsettledUsed;
        }
    }

    // Money owed to the account, in the order it arrives.
    private static final class Receivable {
        final long orderId;
        final String symbol;
        BigDecimal amount;
        final LocalDate tradeDate;
        final LocalDate settlementDate;

        Receivable(long orderId, String symbol, BigDecimal amount, LocalDate tradeDate, LocalDate settlementDate) {
            this.orderId = orderId;
            this.symbol = symbol;
            this.amount = amount;
            this.tradeDate = tradeDate;
            this.settlementDate = settlementDate;
        }
    }

    /**
     * Replays the fills and reports on the account as it stands on {@code asOf}.
     *
     * @param openingCash cash the account started with, by currency: settled by definition, since it was never
     *                    the proceeds of anything
     * @param fills       every filled trade, in any order; they are sorted by trade date here
     */
    public static Report replay(Map<String, BigDecimal> openingCash, List<Fill> fills, LocalDate asOf) {
        return replay(openingCash, fills, List.of(), asOf);
    }

    /**
     * Replays the fills and the cash movements together and reports on the account as it stands on
     * {@code asOf}. Movements dated the same day as a fill are applied first, so money paid in that morning
     * can fund the afternoon's buy.
     *
     * @param openingCash cash the account held before any of this, by currency
     * @param movements   deposits, withdrawals, dividends, fees and conversions, signed
     */
    public static Report replay(Map<String, BigDecimal> openingCash, List<Fill> fills, List<Movement> movements,
                                LocalDate asOf) {
        Map<String, BigDecimal> settled = new HashMap<>();
        openingCash.forEach((currency, amount) -> settled.put(currency, scaled(amount)));

        Map<String, Deque<Receivable>> receivables = new HashMap<>();
        Map<String, Deque<Lot>> lots = new HashMap<>();
        List<Violation> violations = new ArrayList<>();

        List<Fill> ordered = new ArrayList<>(fills);
        ordered.sort(Comparator.comparing(Fill::tradeDate).thenComparingLong(Fill::orderId));

        List<Movement> pendingMovements = new ArrayList<>(movements);
        pendingMovements.sort(Comparator.comparing(Movement::date));
        int nextMovement = 0;

        for (Fill fill : ordered) {
            // Everything that happened on or before this trade date, in cash terms, has happened.
            while (nextMovement < pendingMovements.size()
                    && !pendingMovements.get(nextMovement).date().isAfter(fill.tradeDate())) {
                Movement movement = pendingMovements.get(nextMovement++);
                settled.merge(movement.currency(), scaled(movement.amount()), BigDecimal::add);
            }

            // Anything that settled on or before this trade date is cash now.
            creditMatured(settled, fill.currency(), receivables.get(fill.currency()), fill.tradeDate());

            if (fill.buy()) {
                BigDecimal cost = scaled(fill.amount());
                BigDecimal fromSettled = settled.getOrDefault(fill.currency(), BigDecimal.ZERO).min(cost).max(BigDecimal.ZERO);
                settled.merge(fill.currency(), fromSettled.negate(), BigDecimal::add);

                BigDecimal shortfall = cost.subtract(fromSettled);
                BigDecimal unsettledUsed = BigDecimal.ZERO;
                LocalDate fundsSettleOn = null;

                // Whatever settled cash could not cover is drawn from money still on its way, nearest first.
                Deque<Receivable> queue = receivables.get(fill.currency());
                while (shortfall.signum() > 0 && queue != null && !queue.isEmpty()) {
                    Receivable head = queue.peek();
                    BigDecimal taken = head.amount.min(shortfall);
                    head.amount = head.amount.subtract(taken);
                    shortfall = shortfall.subtract(taken);
                    unsettledUsed = unsettledUsed.add(taken);
                    // The buy is only clean once the last receivable it leaned on has settled.
                    if (fundsSettleOn == null || head.settlementDate.isAfter(fundsSettleOn)) {
                        fundsSettleOn = head.settlementDate;
                    }
                    if (head.amount.signum() == 0) queue.poll();
                }
                // A shortfall left over means the account spent money it never had. Meridian will not fill
                // such an order, so this only happens on a history that predates the cash checks; carry it
                // on the settled balance, where it shows up as the overdraft it is.
                if (shortfall.signum() > 0) {
                    settled.merge(fill.currency(), shortfall.negate(), BigDecimal::add);
                }

                lots.computeIfAbsent(fill.symbol(), s -> new ArrayDeque<>())
                        .add(new Lot(fill.orderId(), fill.quantity(), fundsSettleOn, unsettledUsed));
            } else {
                BigDecimal remaining = fill.quantity();
                Deque<Lot> held = lots.get(fill.symbol());
                boolean flagged = false;
                while (remaining.signum() > 0 && held != null && !held.isEmpty()) {
                    Lot lot = held.peek();
                    BigDecimal taken = lot.quantity.min(remaining);
                    lot.quantity = lot.quantity.subtract(taken);
                    remaining = remaining.subtract(taken);
                    // Sold before the money that bought these shares arrived: a good faith violation. One per
                    // sell order, however many lots it eats through.
                    if (!flagged && lot.fundsSettleOn != null && fill.tradeDate().isBefore(lot.fundsSettleOn)) {
                        violations.add(new Violation(fill.orderId(), lot.buyOrderId, fill.symbol(), fill.currency(),
                                fill.tradeDate(), lot.fundsSettleOn, lot.unsettledUsed));
                        flagged = true;
                    }
                    if (lot.quantity.signum() == 0) held.poll();
                }

                if (fill.settlementDate().isAfter(fill.tradeDate())) {
                    receivables.computeIfAbsent(fill.currency(), c -> new ArrayDeque<>())
                            .add(new Receivable(fill.orderId(), fill.symbol(), scaled(fill.amount()),
                                    fill.tradeDate(), fill.settlementDate()));
                } else {
                    settled.merge(fill.currency(), scaled(fill.amount()), BigDecimal::add);
                }
            }
        }

        // Bring the account up to today: anything left, cash movements included.
        while (nextMovement < pendingMovements.size()) {
            Movement movement = pendingMovements.get(nextMovement++);
            if (!movement.date().isAfter(asOf)) {
                settled.merge(movement.currency(), scaled(movement.amount()), BigDecimal::add);
            }
        }
        receivables.forEach((currency, queue) -> creditMatured(settled, currency, queue, asOf));

        Map<String, BigDecimal> unsettled = new HashMap<>();
        List<Pending> pending = new ArrayList<>();
        receivables.forEach((currency, queue) -> {
            for (Receivable r : queue) {
                if (r.amount.signum() == 0) continue;
                unsettled.merge(currency, r.amount, BigDecimal::add);
                pending.add(new Pending(r.orderId, r.symbol, r.amount, currency, r.tradeDate, r.settlementDate));
            }
        });
        pending.sort(Comparator.comparing(Pending::settlementDate).thenComparingLong(Pending::orderId));

        return new Report(settled, unsettled, pending, violations, restrictedUntil(violations, asOf));
    }

    /**
     * The day a settled-cash restriction lifts, or null when there is none. The third violation inside a rolling
     * twelve months restricts the account for ninety days from that violation.
     */
    static LocalDate restrictedUntil(List<Violation> violations, LocalDate asOf) {
        for (int i = violations.size() - 1; i >= VIOLATIONS_BEFORE_RESTRICTION - 1; i--) {
            Violation third = violations.get(i);
            Violation first = violations.get(i - (VIOLATIONS_BEFORE_RESTRICTION - 1));
            boolean withinWindow = !first.tradeDate().isBefore(third.tradeDate().minusMonths(VIOLATION_WINDOW_MONTHS));
            LocalDate lifts = third.tradeDate().plusDays(RESTRICTION_DAYS);
            if (withinWindow && asOf.isBefore(lifts)) return lifts;
        }
        return null;
    }

    /** Turns every receivable that has reached its settlement date into settled cash. */
    private static void creditMatured(Map<String, BigDecimal> settled, String currency, Deque<Receivable> queue,
                                      LocalDate upTo) {
        if (queue == null) return;
        for (Receivable r : queue) {
            if (!r.settlementDate.isAfter(upTo) && r.amount.signum() > 0) {
                settled.merge(currency, r.amount, BigDecimal::add);
                r.amount = BigDecimal.ZERO;
            }
        }
        queue.removeIf(r -> r.amount.signum() == 0);
    }

    private static BigDecimal scaled(BigDecimal value) {
        return value.setScale(SCALE, RoundingMode.HALF_UP);
    }
}
