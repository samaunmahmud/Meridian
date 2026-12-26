import { describe, expect, it } from "vitest";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { matched, modifiedDietz, moneyWeighted } from "./realReturn";

/**
 * The same worked example the backend's ReturnsTest reads, so the two ports cannot drift. Every
 * expected figure came from scipy's brentq over a present-value function written from the
 * definition — neither implementation produced its own answer key.
 */
const FILE = resolve(process.cwd(), "../meridian-backend/src/test/resources/real-return-example.json");
const example = JSON.parse(readFileSync(FILE, "utf8"));

const EXACT = 1e-12;

describe("what the money earned", () => {
  it.each(example.moneyWeighted.map((c) => [c.name, c]))("%s", (_name, c) => {
    const result = moneyWeighted(c.flows, c.endValue, c.endOn);
    expect(result.rate).toBeCloseTo(c.rate, 12);
    expect(result.unique).toBe(c.unique);
    expect(result.available).toBe(true);
    expect(result.paidIn).toBeCloseTo(c.paidIn, 9);
    expect(result.takenOut).toBeCloseTo(c.takenOut, 9);
    expect(result.profit).toBeCloseTo(c.profit, 9);
  });

  it.each(example.noRate.map((c) => [c.name, c]))("has no rate: %s", (_name, c) => {
    const result = moneyWeighted(c.flows, c.endValue, c.endOn);
    expect(result.available).toBe(false);
    expect(Number.isNaN(result.rate)).toBe(true);
    // What was made is arithmetic and never fails, even when no rate exists.
    expect(result.profit).toBeCloseTo(c.profit, 9);
  });

  it("ignores money moved after the end of the window", () => {
    const first = example.moneyWeighted[0];
    const withLater = [...first.flows, { on: "2026-01-01", amount: 999999 }];
    expect(moneyWeighted(withLater, first.endValue, first.endOn).rate).toBeCloseTo(first.rate, 12);
  });
});

describe("the same money in the benchmark", () => {
  const c = example.matched;
  const priceOn = (day) => {
    let price = NaN;
    for (let i = 0; i < c.priceDays.length; i++) if (c.priceDays[i] <= day) price = c.prices[i];
    return price;
  };

  it("buys the benchmark on the investor's own days", () => {
    const result = matched(c.flows, priceOn, c.endOn);
    expect(result.units).toBeCloseTo(c.units, 10);
    expect(result.endValue).toBeCloseTo(c.endValue, 8);
    expect(result.rate.rate).toBeCloseTo(c.rate, 12);
    expect(result.missed).toBe(c.missed);
  });

  it("sells down to nothing rather than shorting the index", () => {
    // The investor took out money their own portfolio had. A benchmark left owing units is not
    // something anybody could have done.
    const result = matched([{ on: "2022-01-08", amount: 1000 }, { on: "2022-07-08", amount: -50000 }], priceOn, c.endOn);
    expect(result.units).toBe(0);
    expect(result.endValue).toBe(0);
  });

  it("counts money older than the price record as missed rather than inventing a price", () => {
    const result = matched([{ on: "2019-01-01", amount: 1000 }, { on: "2022-01-08", amount: 1000 }], priceOn, c.endOn);
    expect(result.missed).toBe(1);
    expect(result.units).toBeCloseTo(10, 12);
  });

  it("buys at the last price before a day the market was shut", () => {
    const result = matched([{ on: "2022-01-08", amount: 1000 }], priceOn, "2022-02-03");
    expect(result.units).toBeCloseTo(10, 12);
    expect(result.endValue).toBeCloseTo(1040, 10);
  });
});

describe("the approximation brokerages report", () => {
  it("weights each flow by how long it was there", () => {
    const c = example.modifiedDietz;
    expect(modifiedDietz(c.startValue, c.endValue, c.flows, c.startOn, c.endOn)).toBeCloseTo(c.result, 12);
  });

  it("is unavailable rather than wrong when nothing was invested", () => {
    expect(modifiedDietz(0, 0, [], "2024-01-01", "2024-12-31")).toBeNaN();
    expect(modifiedDietz(100, 100, [], "2024-01-01", "2024-01-01")).toBeNaN();
  });
});
