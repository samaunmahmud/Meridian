import { describe, expect, it } from "vitest";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { activity, disposition, holdTimes, mannWhitney, match, mirror, normalCdf, priceOn, returnOver, twoProportions, whatHappenedNext } from "./mirror";

/**
 * The same worked example the backend's TradingMirrorTest reads, so the two ports cannot drift.
 * Its expected figures came from an independent Python implementation using statsmodels and
 * SciPy, which neither side wrote.
 */
const FILE = resolve(process.cwd(), "../meridian-backend/src/test/resources/trading-mirror-example.json");
const example = JSON.parse(readFileSync(FILE, "utf8"));

/** The fixture lists the trading days once and each symbol's closes against them, in order. */
const closes = Object.fromEntries(
  example.symbols.map((symbol) => [
    symbol,
    Object.fromEntries(example.days.map((day, i) => [day, example.closes[symbol][i]])),
  ])
);
const fills = example.fills;
const want = example.expected;

describe("the same trade log the backend reads", () => {
  it("counts the gains and losses taken out of those available exactly as Odean's method does", () => {
    const d = disposition(fills, closes);

    expect(d.gainsRealised).toBe(want.gainsRealised);
    expect(d.gainsAvailable).toBe(want.gainsAvailable);
    expect(d.lossesRealised).toBe(want.lossesRealised);
    expect(d.lossesAvailable).toBe(want.lossesAvailable);
    expect(d.saleDays).toBe(want.saleDays);
    expect(d.pgr).toBeCloseTo(want.pgr, 9);
    expect(d.plr).toBeCloseTo(want.plr, 9);
    expect(d.ratio).toBeCloseTo(want.dispositionRatio, 9);
  });

  it("gets the same z and p from the proportion test as statsmodels", () => {
    const d = disposition(fills, closes);

    expect(d.test.statistic).toBeCloseTo(want.dispositionZ, 7);
    // The p-value runs through an error-function approximation good to about 1.5e-7.
    expect(Math.abs(d.test.pValue - want.dispositionP)).toBeLessThan(2e-7);
  });

  it("matches lots oldest first and gets the same holding times and the same U as SciPy", () => {
    const h = holdTimes(match(fills));

    expect(match(fills).length).toBe(want.closedPositions);
    expect(h.winners).toBe(want.winners);
    expect(h.losers).toBe(want.losers);
    expect(h.medianWinnerHours).toBeCloseTo(want.medianWinnerHours, 9);
    expect(h.medianLoserHours).toBeCloseTo(want.medianLoserHours, 9);
    expect(h.ratio).toBeCloseTo(want.holdRatio, 9);
    expect(h.test.statistic).toBeCloseTo(want.holdU, 9);
    expect(Math.abs(h.test.pValue - want.holdP)).toBeLessThan(2e-7);
  });

  it("follows the sold winners the same number of days and gets the same return", () => {
    const next = whatHappenedNext(fills, closes);

    expect(next.soldWinners).toBe(want.soldWinners);
    expect(next.soldWinnersReturn).toBeCloseTo(want.soldWinnersReturn, 9);
    expect(next.keptLosers).toBe(want.keptLosers);
  });

  it("works out the same turnover and the same first basket left alone", () => {
    const a = activity(fills, closes);

    expect(a.fills).toBe(want.fillCount);
    expect(a.daysActive).toBe(want.daysActive);
    expect(a.turnover).toBeCloseTo(want.turnover, 9);
    expect(a.firstBasketHeld).toBeCloseTo(want.firstBasketHeld, 9);
  });
});

describe("the statistics on their own", () => {
  it("agrees with statsmodels on the proportion test", () => {
    const t = twoProportions(48, 120, 19, 95);
    expect(t.statistic).toBeCloseTo(3.1443681767, 9);
    expect(Math.abs(t.pValue - 0.0016644588)).toBeLessThan(2e-7);
  });

  it("agrees with SciPy on Mann-Whitney, ties and continuity correction included", () => {
    const t = mannWhitney([1.2, 0.5, 3.1, 0.8, 2.2, 1.0, 0.4, 6.0, 1.5, 0.9], [5.0, 12.0, 3.1, 8.5, 20.0, 4.4, 9.1, 3.1, 15.0, 7.2, 2.0, 11.0]);
    expect(t.statistic).toBeCloseTo(8.0, 9);
    expect(Math.abs(t.pValue - 0.0006747195)).toBeLessThan(2e-7);

    const tied = mannWhitney([1, 1, 1, 2, 2], [2, 2, 3, 3, 3]);
    expect(tied.statistic).toBeCloseTo(2.0, 9);
    expect(Math.abs(tied.pValue - 0.0268884541)).toBeLessThan(2e-7);
  });

  it("has a normal CDF good to the approximation's stated error", () => {
    expect(Math.abs(normalCdf(1.96) - 0.975002105)).toBeLessThan(2e-7);
    expect(Math.abs(normalCdf(-1.3) - 0.096800485)).toBeLessThan(2e-7);
    expect(normalCdf(0)).toBeCloseTo(0.5, 9);
  });
});

describe("what it refuses to say", () => {
  it("leaves out a position it has no price for rather than guessing which way it went", () => {
    const d = disposition(
      [
        { at: "2026-03-01", symbol: "A", buy: true, quantity: 10, price: 100 },
        { at: "2026-03-01", symbol: "NOPRICE", buy: true, quantity: 10, price: 100 },
        { at: "2026-03-02", symbol: "A", buy: false, quantity: 10, price: 120 },
      ],
      {}
    );

    expect(d.gainsAvailable).toBe(1);
    expect(d.lossesAvailable).toBe(0);
  });

  it("gives no follow-up return when there is not that much history after the trade", () => {
    const series = Object.fromEntries([...Array(10)].map((_, i) => [`2026-03-${String(i + 1).padStart(2, "0")}`, 100 + i]));

    expect(returnOver({ A: series }, "A", "2026-03-01", 63)).toBeNull();
    expect(returnOver({ A: series }, "A", "2026-03-01", 5)).toBeCloseTo(0.05, 12);
  });

  it("takes a price from the last day that has one rather than skipping a weekend", () => {
    expect(priceOn({ A: { "2026-03-06": 101 } }, "A", "2026-03-08")).toBe(101);
    expect(priceOn({ A: { "2026-03-06": 101 } }, "A", "2026-03-05")).toBeNull();
  });

  it("says nothing from an empty log and divides by nothing", () => {
    const report = mirror([], {});

    expect(report.closedPositions).toBe(0);
    expect(report.activity.turnover).toBe(0);
    // A figure that could not be worked out leaves as null, never as nought: nought would read
    // as "you never take a gain", which is a claim and not an absence.
    expect(report.disposition.ratio).toBeNull();
    expect(report.activity.firstBasketHeld).toBeNull();
    expect(report.headline).toContain("nothing here worth acting on yet");
  });
});
