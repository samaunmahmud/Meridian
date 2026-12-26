import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { createDice, FAMILIES, grid, labAnswer, patternlessMarket, positions, runLab } from "./strategyLab";

// Written by tools/strategy_lab_reference.py; the Java tests read the same file.
const example = JSON.parse(readFileSync("../meridian-backend/src/test/resources/strategy-lab-example.json", "utf8"));

/** Every figure in `expected` is in `actual`, to nine places. Fields the reference doesn't work out are left alone. */
function matches(actual, expected, where = "") {
  if (typeof expected === "number") return expect(actual, where).toBeCloseTo(expected, 9);
  if (Array.isArray(expected)) expect(actual, where).toHaveLength(expected.length);
  for (const key of Object.keys(expected)) matches(actual[key], expected[key], `${where}/${key}`);
  return undefined;
}

describe("the strategy lab against the Python reference", () => {
  it("rolls the same dice as Java and Python", () => {
    const { seed, uniform, shuffleOfTwelve, market } = example.dice;
    const dice = createDice(seed);
    expect(uniform.map(() => dice.next())).toEqual(uniform);
    const twelve = Array.from({ length: 12 }, (_, i) => i);
    createDice(seed).shuffle(twelve);
    expect(twelve).toEqual(shuffleOfTwelve);
    matches(patternlessMarket(seed, 6), market);
  });

  it.each(example.cases.map((one) => [one.name, one]))("%s", (_, one) => {
    const report = runLab(one.closes, one.families, one.cost, one.daysPerYear);
    const { scores, ...rest } = one.expected;
    expect(report.rules.map((r) => [r.family, r.first, r.second, r.level])).toEqual(scores.map((s) => s.rule));
    matches(report.scores, scores.map(({ rule, ...figures }) => figures));
    matches(report, rest);
  });
});

describe("the strategy lab", () => {
  it("never changes a past answer when the future is taken away", () => {
    for (let seed = 1; seed <= 10; seed++) {
      const closes = patternlessMarket(seed, 400);
      const cut = 210 + seed * 15;
      for (const rule of grid(FAMILIES)) {
        expect(positions(rule, closes.slice(0, cut))).toEqual(positions(rule, closes).slice(0, cut));
      }
    }
  });

  it("says how many days it still needs instead of judging too few", () => {
    const answer = labAnswer({ dates: null, closes: patternlessMarket(1, 300), families: ["MOMENTUM"] });
    expect(answer).toMatchObject({ verdict: "NOT_ENOUGH", days: 99, daysNeeded: 480, best: null, luck: null });
  });

  it("raises the bar with each search of the same prices", () => {
    const closes = patternlessMarket(9, 800);
    const [once, fourth] = [1, 4].map((searches) => labAnswer({ dates: null, closes, families: ["MOMENTUM"], searches }).luck);
    expect(once.bar).toBe(0.05);
    expect(fourth.bar).toBe(0.0125);
    expect(fourth.pValue).toBe(once.pValue);
  });
});
