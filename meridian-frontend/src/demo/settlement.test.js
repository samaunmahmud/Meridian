import fs from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { cycleDays, replay, restrictedUntil, settlementDate, violationsInWindow } from "./settlement";

// The same worked example the backend's SettlementFixtureTest uses, and the same figures:
// `tools/settlement_reference.py` works them out with numpy's business-day arithmetic over an explicitly listed
// exchange calendar, so neither implementation is marking its own homework.
const FIXTURES = path.resolve(__dirname, "../../../docs/settlement");

const rows = (name) => {
  const lines = fs
    .readFileSync(path.join(FIXTURES, name), "utf8")
    .split("\n")
    .filter((line) => line.trim() && !line.startsWith("#"));
  const header = lines[0].split(",").map((h) => h.trim());
  return lines.slice(1).map((line) => Object.fromEntries(line.split(",").map((value, i) => [header[i], value.trim()])));
};

const EXPECTED = Object.fromEntries(
  fs
    .readFileSync(path.join(FIXTURES, "expected.properties"), "utf8")
    .split("\n")
    .filter((line) => line.trim() && !line.startsWith("#"))
    .map((line) => {
      const at = line.indexOf("=");
      return [line.slice(0, at).trim(), line.slice(at + 1).trim()];
    }),
);

const OPENING = Object.fromEntries(rows("opening.csv").map((r) => [r.currency, Number(r.amount)]));

// The shares the account already held enter as zero-cost buys dated long before the history: they were paid
// for in cash that settled, so no unsettled money stands behind them.
const FILLS = [
  ...rows("holdings.csv").map((r, i) => ({
    orderId: -(i + 1), symbol: r.symbol, buy: true, quantity: Number(r.quantity), amount: 0,
    currency: "USD", tradeDate: "2020-01-02", settlementDate: "2020-01-02",
  })),
  ...rows("trades.csv").map((r) => ({
    orderId: Number(r.order_id),
    symbol: r.symbol,
    buy: r.side === "BUY",
    quantity: Number(r.quantity),
    amount: Number(r.amount),
    currency: r.currency,
    tradeDate: r.trade_date,
    settlementDate: settlementDate(r.venue, r.trade_date),
  })),
];

const money = (value) => Number(value).toFixed(4);

describe("the demo's settlement arithmetic against an independent reference", () => {
  it("settles every trade on the day the reference says", () => {
    for (const fill of FILLS) {
      const expected = EXPECTED[`settles.${fill.orderId}`];
      if (!expected) continue; // the pre-held lots, which have no settlement of their own
      expect(fill.settlementDate, `order ${fill.orderId}`).toBe(expected);
    }
    expect(FILLS.filter((f) => EXPECTED[`settles.${f.orderId}`])).toHaveLength(17);
  });

  for (const label of ["restricted", "later"]) {
    it(`reads the account the same way as the reference (${label})`, () => {
      const asOf = EXPECTED[`${label}.asOf`];
      const report = replay(OPENING, FILLS, [], asOf);

      for (const currency of Object.keys(OPENING)) {
        expect(money(report.settled[currency] ?? 0), `${label} settled ${currency}`)
          .toBe(EXPECTED[`${label}.settled.${currency}`]);
        expect(money(report.unsettled[currency] ?? 0), `${label} unsettled ${currency}`)
          .toBe(EXPECTED[`${label}.unsettled.${currency}`]);
      }

      expect(report.pending).toHaveLength(Number(EXPECTED[`${label}.pending.count`]));
      report.pending.forEach((pending, i) => {
        expect(String(pending.orderId)).toBe(EXPECTED[`${label}.pending.${i}.orderId`]);
        expect(money(pending.amount)).toBe(EXPECTED[`${label}.pending.${i}.amount`]);
        expect(pending.settlementDate).toBe(EXPECTED[`${label}.pending.${i}.settles`]);
      });

      expect(report.violations).toHaveLength(Number(EXPECTED[`${label}.violations.count`]));
      report.violations.forEach((violation, i) => {
        const key = `${label}.violations.${i}`;
        expect(String(violation.sellOrderId)).toBe(EXPECTED[`${key}.sellOrderId`]);
        expect(String(violation.buyOrderId)).toBe(EXPECTED[`${key}.buyOrderId`]);
        expect(violation.symbol).toBe(EXPECTED[`${key}.symbol`]);
        expect(violation.tradeDate).toBe(EXPECTED[`${key}.tradeDate`]);
        expect(violation.fundsSettleOn).toBe(EXPECTED[`${key}.fundsSettleOn`]);
        expect(money(violation.unsettledUsed)).toBe(EXPECTED[`${key}.unsettledUsed`]);
      });

      const restricted = EXPECTED[`${label}.restrictedUntil`];
      expect(report.restrictedUntil ?? "none").toBe(restricted);
    });
  }
});

describe("the settlement cycle by venue and trade date", () => {
  it("shortens on the published dates and not before", () => {
    expect(cycleDays("US", "2024-05-24")).toBe(2);
    expect(cycleDays("US", "2024-05-28")).toBe(1);
    expect(cycleDays("UK_EU", "2027-10-08")).toBe(2);
    expect(cycleDays("UK_EU", "2027-10-11")).toBe(1);
    expect(cycleDays("CRYPTO", "2024-05-24")).toBe(0);
  });

  it("counts settlement days, so a weekend and a holiday do not count", () => {
    // Thursday 6 June 2026 on T+2 reaches the Monday.
    expect(settlementDate("US", "2026-06-04", 2)).toBe("2026-06-08");
    // Thursday 23 May 2024 on T+2 loses a day to Memorial Day.
    expect(settlementDate("US", "2024-05-23")).toBe("2024-05-28");
  });

  it("settles crypto on the day it trades, weekend or not", () => {
    expect(settlementDate("CRYPTO", "2024-06-01")).toBe("2024-06-01");
  });
});

describe("the consequence of repeated violations", () => {
  const violation = (id, tradeDate) => ({
    sellOrderId: id, buyOrderId: id - 1, symbol: "ACME", currency: "USD",
    tradeDate, fundsSettleOn: tradeDate, unsettledUsed: 10,
  });

  it("restricts the account for ninety days from the third violation in a year", () => {
    const three = [violation(1, "2026-01-05"), violation(2, "2026-03-09"), violation(3, "2026-06-01")];
    expect(restrictedUntil(three, "2026-06-02")).toBe("2026-08-30");
    expect(restrictedUntil(three.slice(0, 2), "2026-03-10")).toBeNull();
    expect(restrictedUntil(three, "2026-08-30")).toBeNull();
  });

  it("does not count a violation older than the rolling year", () => {
    const spread = [violation(1, "2025-01-06"), violation(2, "2026-03-09"), violation(3, "2026-06-01")];
    expect(restrictedUntil(spread, "2026-06-02")).toBeNull();
    expect(violationsInWindow(spread, "2026-06-01")).toHaveLength(2);
  });
});
