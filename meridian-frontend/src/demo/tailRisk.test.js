import fs from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { BASEL_TAIL, backtest, gaussian, historical, independenceLr, inverseNormalCdf, kupiecLr, normalCdf, quantile, scaleOverDays } from "./tailRisk";

// The same worked example the backend's TailRiskTest uses, and the same figures: `tools/tail_risk_reference.py`
// works them out in numpy and scipy, so neither implementation is marking its own homework.
const FIXTURES = path.resolve(__dirname, "../../../docs/tail");
const RETURNS = fs.readFileSync(path.join(FIXTURES, "returns.csv"), "utf8").trim().split("\n").map(Number);
const EXPECTED = Object.fromEntries(
  fs
    .readFileSync(path.join(FIXTURES, "expected.properties"), "utf8")
    .split("\n")
    .filter((line) => line.trim() && !line.startsWith("#"))
    .map((line) => line.split("="))
    .map(([key, value]) => [key.trim(), Number(value)]),
);

// Equal to about fifteen significant figures: the two implementations should agree to floating-point noise, not just
// to the second decimal place the screen shows.
const matches = (got, key) => expect(got).toBeCloseTo(EXPECTED[key], 12);

describe("the tail figures against an independent reference", () => {
  it("is measuring the fixture the reference measured", () => {
    expect(RETURNS).toHaveLength(EXPECTED.returns);
    expect(BASEL_TAIL).toBeCloseTo(EXPECTED.tail, 15);
  });

  it("works out value at risk and expected shortfall both ways", () => {
    const observed = historical(RETURNS);
    const normal = gaussian(RETURNS);
    matches(observed.valueAtRisk, "historical.var");
    matches(observed.expectedShortfall, "historical.es");
    matches(normal.valueAtRisk, "normal.var");
    matches(normal.expectedShortfall, "normal.es");
    matches(scaleOverDays(observed.expectedShortfall, 10), "historical.es.tenDay");
    matches(inverseNormalCdf(BASEL_TAIL), "normal.inverse.025");
  });

  it("walks the history forward and counts what the forecast missed", () => {
    const b = backtest(RETURNS, BASEL_TAIL, EXPECTED.window);
    expect(b.days).toBe(EXPECTED["backtest.days"]);
    expect(b.breaches).toBe(EXPECTED["backtest.breaches"]);
    matches(b.expectedBreaches, "backtest.expected");
    matches(b.countStatistic, "backtest.kupiec");
    matches(b.clusterStatistic, "backtest.independence");
    matches(b.shortfallZ, "backtest.z2");
    expect(b.countOk && b.clusterOk && b.shortfallOk).toBe(true);
  });
});

describe("what the figures mean", () => {
  it("shows the bell curve letting a fat tail off lightly", () => {
    const observed = historical(RETURNS);
    const normal = gaussian(RETURNS);
    expect(observed.expectedShortfall).toBeGreaterThan(normal.expectedShortfall);
    expect(observed.expectedShortfall).toBeGreaterThanOrEqual(observed.valueAtRisk);
  });

  it("catches a forecast that is far too small", () => {
    // Quiet for a long while, then a run of much deeper falls than the quiet window ever saw.
    const daily = Array.from({ length: 400 }, (_, i) => (i < 300 ? 0.002 * Math.sin(i) : -0.03 + 0.002 * Math.sin(i)));
    const b = backtest(daily, BASEL_TAIL, 250);
    expect(b.breaches).toBeGreaterThan(b.expectedBreaches * 3);
    expect(b.countOk).toBe(false);
    expect(b.shortfallOk).toBe(false);
  });

  it("tells breaches that arrive together apart from breaches that do not", () => {
    const clustered = Array.from({ length: 200 }, (_, i) => (i >= 100 && i < 105 ? 1 : 0));
    const spread = Array.from({ length: 200 }, (_, i) => (i % 37 === 0 && i < 185 ? 1 : 0));
    expect(independenceLr(clustered)).toBeGreaterThan(3.841458820694124);
    expect(independenceLr(spread)).toBeLessThan(3.841458820694124);
    expect(independenceLr(Array(200).fill(0))).toBe(0);
  });

  it("is surprised by too many breaches and by none at all", () => {
    expect(kupiecLr(400, 10)).toBeLessThan(3.841458820694124); // 2.5% of 400 days, exactly as forecast
    expect(kupiecLr(400, 25)).toBeGreaterThan(3.841458820694124);
    expect(kupiecLr(400, 0)).toBeGreaterThan(3.841458820694124);
    expect(() => kupiecLr(10, 11)).toThrow();
  });

  it("says it does not know rather than guessing", () => {
    expect(historical(Array(39).fill(0).map((_, i) => (i % 7) / 100))).toBeNull();
    expect(gaussian([0.01])).toBeNull();
    expect(gaussian([0.01, 0.01, 0.01])).toBeNull(); // no spread to fit a curve to is not the same as no risk
    expect(backtest(Array(300).fill(0), BASEL_TAIL, 300)).toBeNull();
    expect(backtest(Array(300).fill(0), BASEL_TAIL, 20)).toBeNull();
  });

  it("puts a quantile between the days either side of it", () => {
    const sorted = [-0.04, -0.02, 0, 0.01, 0.05];
    expect(quantile(sorted, 0)).toBe(-0.04);
    expect(quantile(sorted, 1)).toBe(0.05);
    expect(quantile(sorted, 0.125)).toBeCloseTo(-0.03, 15);
    expect(quantile([0.07], 0.3)).toBe(0.07);
  });

  it("has a normal curve that is its own inverse", () => {
    for (const p of [1e-10, 1e-4, 0.025, 0.5, 0.975, 1 - 1e-10]) {
      expect(normalCdf(inverseNormalCdf(p))).toBeCloseTo(p, 12);
    }
    expect(normalCdf(0)).toBeCloseTo(0.5, 14);
    expect(() => inverseNormalCdf(0)).toThrow();
    expect(() => inverseNormalCdf(1)).toThrow();
  });
});
