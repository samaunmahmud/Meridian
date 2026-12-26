// @vitest-environment node
import { existsSync, readFileSync } from "node:fs";
import { resolve } from "node:path";
import { describe, expect, it } from "vitest";
import { executionCost, impactFraction, spreadFrom, volatilityFrom } from "./executionCost";

const FILE = resolve(process.cwd(), "../meridian-backend/src/test/resources/execution-cost-examples.json");

// ExecutionCostsTest.java runs the same file, so the demo and the server cannot disagree about what a
// market order costs. The spread and volatility in it were themselves checked against financetoolkit,
// an independent implementation of both papers.
describe.skipIf(!existsSync(FILE))("agrees with the server on what a market order costs", () => {
  const examples = existsSync(FILE) ? JSON.parse(readFileSync(FILE, "utf8")) : [];

  it.each(examples.map((e) => [e.name, e]))("%s", (_, example) => {
    const days = example.days.map(([high, low, close], i) => ({ day: `2026-11-${String(2 + i).padStart(2, "0")}`, high, low, close }));
    const spread = spreadFrom(days);
    const volatility = volatilityFrom(days);

    if (example.spread == null) expect(spread).toBeNull();
    else expect(spread).toBeCloseTo(example.spread, 8);
    if (example.volatility == null) expect(volatility).toBeNull();
    else expect(volatility).toBeCloseTo(example.volatility, 8);

    const cost = executionCost(example.side, example.referencePrice, example.quantity, spread, volatility, example.volume);
    expect(cost.spreadCost).toBeCloseTo(example.spreadCost, 4);
    expect(cost.impactCost).toBeCloseTo(example.impactCost, 4);
    expect(cost.totalCost).toBeCloseTo(example.totalCost, 4);
    expect(cost.fillPrice).toBeCloseTo(example.fillPrice, 4);
    expect(cost.totalBps).toBeCloseTo(example.totalBps, 2);
    expect(cost.capped).toBe(example.capped);
  });
});

describe("the cost model on its own", () => {
  it("grows with the root of the size, not the size", () => {
    const small = impactFraction(0.02, 10000, 1000000);
    const fourTimes = impactFraction(0.02, 40000, 1000000);

    expect(small).toBeCloseTo(0.0014, 7);
    expect(fourTimes).toBeCloseTo(2 * small, 7);
  });

  it("leaves the size out rather than guessing a volume", () => {
    expect(impactFraction(0.02, 1000, null)).toBeNull();
    expect(impactFraction(null, 1000, 1000000)).toBeNull();

    const cost = executionCost("BUY", 190, 100, 0.002, 0.02, null);
    expect(cost.impactCost).toBe(0);
    expect(cost.basis).toContain("no volume for it");
  });

  it("charges a buy and a sell the same amount in opposite directions", () => {
    const buy = executionCost("BUY", 200, 100, 0.004, 0.01, 10000000);
    const sell = executionCost("SELL", 200, 100, 0.004, 0.01, 10000000);

    expect(buy.fillPrice - 200).toBeCloseTo(200 - sell.fillPrice, 6);
    expect(buy.spreadCost).toBeCloseTo(0.4, 6);
  });

  it("says plainly when it has nothing to work from", () => {
    const cost = executionCost("BUY", 190, 100, null, null, null);

    expect(cost.fillPrice).toBe(190);
    expect(cost.totalCost).toBe(0);
    expect(cost.basis).toBe("No spread or volume history for this ticker yet, so this fills at the last traded price.");
  });
});
