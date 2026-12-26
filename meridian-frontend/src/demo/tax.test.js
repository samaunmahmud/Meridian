// @vitest-environment node
import { existsSync, readFileSync } from "node:fs";
import { resolve } from "node:path";
import { describe, expect, it } from "vitest";
import { capitalGains, taxReport } from "./tax";

const FILE = resolve(process.cwd(), "../meridian-backend/src/test/resources/hmrc-examples.json");

// CapitalGainsTest.java runs the same file, so the demo and the server can't disagree on HMRC's own answers.
describe.skipIf(!existsSync(FILE))("agrees with HMRC's own examples", () => {
  const examples = existsSync(FILE) ? JSON.parse(readFileSync(FILE, "utf8")) : [];
  it.each(examples.map((e) => [e.name, e]))("%s", (_, example) => {
    const { disposals, pool } = capitalGains(example.trades.map(([type, date, quantity, value]) => ({ buy: type === "BUY", date, quantity, value, fee: 0 })));
    expect(disposals.map((d) => ({ date: d.date, gain: d.gain, matches: d.matches.map((m) => [m.rule, m.quantity, m.cost]) }))).toEqual(example.disposals);
    expect([pool.quantity, Math.round(pool.cost * 100) / 100]).toEqual(example.pool);
  });
});

const trade = (buy, at, quantity, value, symbol = "KO") => ({ symbol, name: symbol, buy, at: Date.parse(at), quantity, value, fee: 1 });

it("puts a sale just after midnight in London in the new tax year", () => {
  const trades = [trade(true, "2026-01-10T15:00:00Z", 2, 100), trade(false, "2026-04-05T22:30:00Z", 1, 80), trade(false, "2026-04-05T23:30:00Z", 1, 90)];
  const now = Date.parse("2026-12-23T12:00:00Z");
  expect(taxReport(trades, now, "2025-26").sales.map((s) => s.date)).toEqual(["2026-04-05"]);
  expect(taxReport(trades, now).sales.map((s) => s.date)).toEqual(["2026-04-06"]);
  expect(taxReport(trades, now, "2024-25")).toBeNull();
});

it("takes losses and then the allowance off before the tax", () => {
  const now = Date.parse("2026-12-23T12:00:00Z");
  const report = taxReport([
    trade(true, "2026-05-01T12:00:00Z", 10, 1000), trade(false, "2026-07-01T12:00:00Z", 10, 8002),
    trade(true, "2026-05-01T12:00:00Z", 10, 1000, "JPM"), trade(false, "2026-12-01T12:00:00Z", 10, 502, "JPM"),
  ], now);
  expect(report).toMatchObject({ gains: 7000, losses: 500, net: 6500, taxable: 3500, basicTax: 630, higherTax: 840 });
  expect(report.buyBacks).toEqual([{ symbol: "JPM", soldOn: "2026-12-01", until: "2026-12-31", quantity: 10 }]);
});

it("doesn't guess the tax for a year whose rates it doesn't know", () => {
  const report = taxReport([trade(true, "2030-05-01T12:00:00Z", 1, 10), trade(false, "2030-06-20T12:00:00Z", 1, 20)], Date.parse("2030-08-01T12:00:00Z"));
  expect(report).toMatchObject({ net: 8, allowance: null, taxable: null, basicTax: null, higherTax: null });
});
