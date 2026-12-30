// Settlement, in the browser demo: the day a trade's money actually changes hands, how much of the account's
// cash has arrived, and where the history spent money that had not.
//
// The same rules as the backend's SettlementRules.java and CashLedger.java, and held to the same worked example
// (see settlement.test.js), so the demo and the server cannot drift apart.
//
//   US equities settle T+1 from 28 May 2024, T+2 before it (SEC, "Shortening the Securities Transaction
//     Settlement Cycle", Release Nos. 34-96930 and IA-6239, adopted 15 February 2023; compliance date
//     28 May 2024).
//   UK and EU equities settle T+1 from 11 October 2027, T+2 before it (UK Accelerated Settlement Taskforce
//     final implementation plan, 6 February 2025; the EU's CSDR amendment applies from the same date).
//   Crypto settles T+0: an on-chain transfer settles on confirmation.
//
// A good faith violation is a position opened with unsettled funds and closed before the funds behind it have
// settled. Three inside a rolling twelve months restrict a real account to settled cash for ninety days.
import { addDays, isTradingDay } from "./calendar";

export const US_T1_FROM = "2024-05-28";
export const UK_EU_T1_FROM = "2027-10-11";
export const VIOLATION_WINDOW_MONTHS = 12;
export const VIOLATIONS_BEFORE_RESTRICTION = 3;
export const RESTRICTION_DAYS = 90;

const weekday = (date) => {
  const day = new Date(`${date}T12:00:00Z`).getUTCDay();
  return day !== 0 && day !== 6;
};

/** How many settlement days after the trade date a venue settles on. */
export function cycleDays(venue, tradeDate) {
  if (venue === "CRYPTO") return 0;
  if (venue === "UK_EU") return tradeDate < UK_EU_T1_FROM ? 2 : 1;
  return tradeDate < US_T1_FROM ? 2 : 1;
}

/**
 * The day a trade settles: `days` settlement days strictly after the trade date, skipping the days the venue
 * does not settle on. T+0 settles on the trade date itself, whatever day that is.
 */
export function settlementDate(venue, tradeDate, days = cycleDays(venue, tradeDate)) {
  if (days === 0) return tradeDate;
  // UK and EU trades settle on weekdays: the demo carries no UK holiday calendar, as docs/settlement.md says.
  const settles = venue === "US" ? isTradingDay : weekday;
  let date = tradeDate;
  for (let moved = 0; moved < days; ) {
    date = addDays(date, 1);
    if (settles(date)) moved += 1;
  }
  return date;
}

/** The same calendar day `months` months earlier, clamped to the end of a shorter month. */
export function monthsBefore(date, months) {
  const [year, month, day] = date.split("-").map(Number);
  const index = year * 12 + (month - 1) - months;
  const shiftedYear = Math.floor(index / 12);
  const shiftedMonth = (index % 12) + 1;
  const lastDay = new Date(Date.UTC(shiftedYear, shiftedMonth, 0)).getUTCDate();
  const clamped = Math.min(day, lastDay);
  return `${shiftedYear}-${String(shiftedMonth).padStart(2, "0")}-${String(clamped).padStart(2, "0")}`;
}

const round = (value) => Math.round(value * 1e4) / 1e4;

/**
 * Replays trades and cash movements the way a cash brokerage account would.
 *
 * @param opening  cash the account held before any of this, by currency
 * @param fills    [{ orderId, symbol, buy, quantity, amount, currency, tradeDate, settlementDate }]
 * @param movements [{ date, currency, amount }] — deposits, fees and the like, signed, settled at once
 * @param asOf     the day the account is read on
 */
export function replay(opening, fills, movements, asOf) {
  const settled = { ...opening };
  const receivables = {};
  const lots = {};
  const violations = [];

  const add = (currency, amount) => {
    settled[currency] = round((settled[currency] ?? 0) + amount);
  };

  const creditMatured = (currency, upTo) => {
    const queue = receivables[currency];
    if (!queue) return;
    for (const r of queue) {
      if (r.settlementDate <= upTo && r.amount > 0) {
        add(currency, r.amount);
        r.amount = 0;
      }
    }
    receivables[currency] = queue.filter((r) => r.amount > 0);
  };

  const ordered = [...fills].sort((a, b) => (a.tradeDate === b.tradeDate ? a.orderId - b.orderId : a.tradeDate < b.tradeDate ? -1 : 1));
  const pendingMovements = [...movements].sort((a, b) => (a.date < b.date ? -1 : a.date > b.date ? 1 : 0));
  let nextMovement = 0;

  for (const fill of ordered) {
    while (nextMovement < pendingMovements.length && pendingMovements[nextMovement].date <= fill.tradeDate) {
      const movement = pendingMovements[nextMovement++];
      add(movement.currency, movement.amount);
    }
    creditMatured(fill.currency, fill.tradeDate);

    if (fill.buy) {
      const cost = round(fill.amount);
      const fromSettled = Math.max(0, Math.min(settled[fill.currency] ?? 0, cost));
      add(fill.currency, -fromSettled);

      let shortfall = round(cost - fromSettled);
      let unsettledUsed = 0;
      let fundsSettleOn = null;

      const queue = receivables[fill.currency] ?? [];
      while (shortfall > 0 && queue.length) {
        const head = queue[0];
        const taken = Math.min(head.amount, shortfall);
        head.amount = round(head.amount - taken);
        shortfall = round(shortfall - taken);
        unsettledUsed = round(unsettledUsed + taken);
        // The buy is only clean once the last receivable it leaned on has settled.
        if (fundsSettleOn === null || head.settlementDate > fundsSettleOn) fundsSettleOn = head.settlementDate;
        if (head.amount === 0) queue.shift();
      }
      // Meridian will not fill an order it cannot fund, so a leftover shortfall only turns up on a history
      // written before the cash checks. Carry it on the settled balance, where it reads as the overdraft it is.
      if (shortfall > 0) add(fill.currency, -shortfall);

      (lots[fill.symbol] ??= []).push({ buyOrderId: fill.orderId, quantity: fill.quantity, fundsSettleOn, unsettledUsed });
    } else {
      let remaining = fill.quantity;
      const held = lots[fill.symbol] ?? [];
      let flagged = false;
      while (remaining > 0 && held.length) {
        const lot = held[0];
        const taken = Math.min(lot.quantity, remaining);
        lot.quantity = round(lot.quantity - taken);
        remaining = round(remaining - taken);
        // Sold before the money that bought these shares arrived. One violation per sell order, however many
        // lots it eats through.
        if (!flagged && lot.fundsSettleOn !== null && fill.tradeDate < lot.fundsSettleOn) {
          violations.push({
            sellOrderId: fill.orderId, buyOrderId: lot.buyOrderId, symbol: fill.symbol, currency: fill.currency,
            tradeDate: fill.tradeDate, fundsSettleOn: lot.fundsSettleOn, unsettledUsed: lot.unsettledUsed,
          });
          flagged = true;
        }
        if (lot.quantity === 0) held.shift();
      }

      if (fill.settlementDate > fill.tradeDate) {
        (receivables[fill.currency] ??= []).push({
          orderId: fill.orderId, symbol: fill.symbol, amount: round(fill.amount),
          tradeDate: fill.tradeDate, settlementDate: fill.settlementDate,
        });
      } else {
        add(fill.currency, round(fill.amount));
      }
    }
  }

  while (nextMovement < pendingMovements.length) {
    const movement = pendingMovements[nextMovement++];
    if (movement.date <= asOf) add(movement.currency, movement.amount);
  }
  for (const currency of Object.keys(receivables)) creditMatured(currency, asOf);

  const unsettled = {};
  const pending = [];
  for (const [currency, queue] of Object.entries(receivables)) {
    for (const r of queue) {
      if (r.amount === 0) continue;
      unsettled[currency] = round((unsettled[currency] ?? 0) + r.amount);
      pending.push({ ...r, currency });
    }
  }
  pending.sort((a, b) => (a.settlementDate === b.settlementDate ? a.orderId - b.orderId : a.settlementDate < b.settlementDate ? -1 : 1));

  return { settled, unsettled, pending, violations, restrictedUntil: restrictedUntil(violations, asOf) };
}

/** The day a settled-cash restriction lifts, or null when there is none. */
export function restrictedUntil(violations, asOf) {
  for (let i = violations.length - 1; i >= VIOLATIONS_BEFORE_RESTRICTION - 1; i -= 1) {
    const third = violations[i];
    const first = violations[i - (VIOLATIONS_BEFORE_RESTRICTION - 1)];
    const withinWindow = first.tradeDate >= monthsBefore(third.tradeDate, VIOLATION_WINDOW_MONTHS);
    const lifts = addDays(third.tradeDate, RESTRICTION_DAYS);
    if (withinWindow && asOf < lifts) return lifts;
  }
  return null;
}

/** Violations inside the rolling window ending on `asOf`. */
export function violationsInWindow(violations, asOf) {
  const from = monthsBefore(asOf, VIOLATION_WINDOW_MONTHS);
  return violations.filter((v) => v.tradeDate > from);
}
