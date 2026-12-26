import { describe, expect, it } from "vitest";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { averageTrueRange, historicalTouches, normalCdf, standardDeviation, touchChance } from "./stops";

/**
 * The same worked example the backend's StopDistanceFixtureTest reads, so the two ports cannot
 * drift. The closed-form figures came from SciPy, and the formula behind them was verified against
 * a Monte Carlo of the random walk itself — neither implementation wrote its own answer key.
 */
const FILE = resolve(process.cwd(), "../meridian-backend/src/test/resources/stop-distance-example.json");
const example = JSON.parse(readFileSync(FILE, "utf8"));

/**
 * The erf approximation is good to about 1.5e-7 absolute, so figures are held to six places
 * (a tolerance of 5e-7) and no tighter. Seven places would be 5e-8, which is inside the
 * approximation's own error, and a test that demands more precision than the method has is a test
 * that will fail for being right.
 */
const PLACES = 6;

describe("the chance of a stop being touched", () => {
  it.each(example.touchChance.map((c) => [c.name, c]))("%s", (_name, c) => {
    expect(touchChance(c.drop, c.dailySigma, c.days)).toBeCloseTo(c.chance, PLACES);
  });

  it("converges on the closed form as the simulation takes finer steps", () => {
    // Not a test of the code so much as a record of why the figure is believed: the Monte Carlo
    // approaches it from below, which is exactly how barrier discretisation behaves.
    const c = example.touchChance[0];
    const steps = Object.values(c.monteCarlo);

    for (let i = 1; i < steps.length; i++) expect(steps[i]).toBeGreaterThan(steps[i - 1]);
    expect(steps[steps.length - 1]).toBeLessThan(c.chance);
    expect(c.chance - steps[steps.length - 1]).toBeLessThan(0.01);
  });

  it("measures the barrier in logs, because a tenth off is not minus a tenth", () => {
    const correct = touchChance(0.1, 0.02, 20);
    const ifItUsedTheFractionDirectly = 2 * normalCdf(-0.1 / (0.02 * Math.sqrt(20)));

    expect(correct).toBeLessThan(ifItUsedTheFractionDirectly);
  });

  it("counts touching rather than finishing below, which differ by a factor of two", () => {
    const touch = touchChance(0.05, 0.02, 20);
    const endBelow = normalCdf(Math.log(0.95) / (0.02 * Math.sqrt(20)));

    expect(touch).toBeCloseTo(2 * endBelow, 12);
  });

  it("treats a stop at or above the price as certain", () => {
    expect(touchChance(0, 0.02, 20)).toBe(1);
    expect(touchChance(-0.05, 0.02, 20)).toBe(1);
  });

  it("gives no figure rather than a false one when the volatility is unknown", () => {
    expect(touchChance(0.05, 0, 20)).toBeNaN();
    expect(touchChance(0.05, NaN, 20)).toBeNaN();
    expect(touchChance(0.05, 0.02, 0)).toBeNaN();
  });
});

describe("the small maths", () => {
  it.each(example.normalCdf.map((c) => [c.z, c.value]))("Phi(%s)", (z, value) => {
    expect(normalCdf(z)).toBeCloseTo(value, PLACES);
  });

  it("uses the sample standard deviation, because the mean came from the same data", () => {
    const c = example.standardDeviation;
    expect(standardDeviation(c.values)).toBeCloseTo(c.result, 11);
    expect(standardDeviation([1])).toBeNaN();
  });
});

describe("the average true range", () => {
  it("counts the gaps between days, not just each bar's own range", () => {
    const c = example.averageTrueRange;
    expect(averageTrueRange(c.bars, c.days)).toBeCloseTo(c.result, 11);
  });

  it("catches a gap down beyond the day's own range, which is what it is for", () => {
    const c = example.gapDown;
    expect(averageTrueRange(c.bars, c.days)).toBeCloseTo(c.result, 11);
  });
});

describe("what actually happened", () => {
  it("reads each day's low, because a stop is touched intraday", () => {
    const c = example.intradayDip;
    expect(historicalTouches(c.bars, c.drop, c.days)).toEqual({ touched: c.touched, windows: c.windows });
  });

  it("counts no windows rather than one when the record is shorter than the window", () => {
    expect(historicalTouches([{ high: 1, low: 1, close: 1 }], 0.05, 20)).toEqual({ touched: 0, windows: 0 });
  });
});
