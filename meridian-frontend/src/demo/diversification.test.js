import { describe, expect, it } from "vitest";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { diversification, standardDeviation, dailyReturns, correlationOf } from "./diversification";

/**
 * The same worked example the backend's DiversificationTest reads, so the two ports cannot drift.
 * Its expected figures came from numpy, which neither side wrote.
 */
const FILE = resolve(process.cwd(), "../meridian-backend/src/test/resources/diversification-example.json");
const example = JSON.parse(readFileSync(FILE, "utf8"));

const fromExample = () =>
  ["A", "B", "C"].map((symbol) => ({
    symbol,
    weight: example.weights[symbol],
    closes: example.closes[symbol],
  }));

describe("how spread out the holdings really are", () => {
  it("matches numpy, and the backend, on every figure", () => {
    const spread = diversification(fromExample());

    expect(spread.ratio).toBe(example.expected.ratio);
    expect(spread.independentBets).toBe(example.expected.independentBets);
    expect(spread.portfolioVolatility).toBe(example.expected.portfolioVolPct);
    expect(spread.averageVolatility).toBe(example.expected.averageVolPct);
    expect(spread.averageCorrelation).toBe(example.expected.averageCorrelation);
    expect(spread.closestPair).toEqual(example.expected.closestPair);
  });

  it("says what it adds up to, and which two move together", () => {
    expect(diversification(fromExample()).summary)
      .toBe(
        "These 3 holdings behave like about 1.8 independent ones: they move together more than their number suggests." +
          " A and B move together most (correlation 0.82); the average pair is 0.42.",
      );
  });

  it("calls two holdings that cancel a hedge, not perfect diversification", () => {
    const up = Array.from({ length: 60 }, (_, i) => 0.01 * Math.sin(i));
    const walk = (returns) => returns.reduce((closes, r) => [...closes, closes.at(-1) * (1 + r)], [100]);

    const spread = diversification([
      { symbol: "UP", weight: 0.5, closes: walk(up) },
      { symbol: "DOWN", weight: 0.5, closes: walk(up.map((r) => -r)) },
    ]);

    expect(spread.averageCorrelation).toBe(-1);
    expect(spread.independentBets).toBe(2);
    expect(spread.summary).toContain("hedge rather than a spread");
  });

  it("names a holding it had to leave out rather than dropping it quietly", () => {
    const spread = diversification([
      ...fromExample(),
      { symbol: "NEW", weight: 0.1, closes: [100, 101, 102] },
    ]);

    expect(spread.holdingsCounted).toBe(3);
    expect(spread.skipped).toEqual(["NEW"]);
    expect(spread.summary).toContain("Left out for want of price history: NEW");
  });

  it("says nothing when there is only one thing to say it about", () => {
    expect(diversification([])).toBeNull();
    expect(diversification([fromExample()[0]])).toBeNull();
  });

  it("agrees with the textbook on the pieces", () => {
    // numpy: np.std([0.01, -0.02, 0.015, 0.0, 0.03], ddof=1)
    expect(standardDeviation([0.01, -0.02, 0.015, 0.0, 0.03])).toBeCloseTo(0.0185742, 6);
    expect(dailyReturns([100, 110, 99])).toEqual([expect.closeTo(0.1, 10), expect.closeTo(-0.1, 10)]);
    expect(dailyReturns([100])).toEqual([]);
    expect(correlationOf(0.5, 0, 2)).toBe(0);
  });
});
