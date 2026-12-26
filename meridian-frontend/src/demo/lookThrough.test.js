import { describe, expect, it } from "vitest";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { covered, lookThrough, shared } from "./lookThrough";

/**
 * The same worked examples the backend's LookThroughFixtureTest reads, so the two ports cannot
 * drift. The answers came from a third implementation in Python written from the definitions, so
 * neither port wrote its own answer key.
 */
const FILE = resolve(process.cwd(), "../meridian-backend/src/test/resources/look-through-example.json");
const example = JSON.parse(readFileSync(FILE, "utf8"));

// Fractions live between 0 and 1, where twelve decimal places is still well inside what a double
// holds, so the shares are pinned hard.
const PLACES = 12;

// Money is not. `invested` runs to thousands, and one unit in the last place of a double that size
// is about 1e-12 already, so asking for twelve decimal places there is asking for more digits than
// exist. There is a real difference to absorb as well: the answer key is Python, whose built-in
// sum compensates for rounding as it goes, while both ports add up in a plain loop. The key is
// kept at the more accurate value rather than degraded to match, and the ports are allowed the
// ordinary error of adding doubles -- a thousandth of a penny on six thousand pounds.
const MONEY_PLACES = 9;

describe("the shared worked examples", () => {
  for (const one of example.cases) {
    it(one.name, () => {
      const got = lookThrough(one.positions, one.funds);

      expect(got.invested).toBeCloseTo(one.invested, MONEY_PLACES);
      expect(got.seenThrough).toBeCloseTo(one.seenThrough, PLACES);
      expect(got.unattributed).toBeCloseTo(one.unattributed, PLACES);
      expect(got.holdings.atLeast).toBeCloseTo(one.atLeast, PLACES);
      expect(got.holdings.atMost).toBeCloseTo(one.atMost, PLACES);

      expect(got.exposures.map((e) => e.symbol)).toEqual(one.exposures.map((e) => e.symbol));
      got.exposures.forEach((e, i) => {
        expect(e.through).toBe(one.exposures[i].through);
        expect(e.share).toBeCloseTo(one.exposures[i].share, PLACES);
        expect(e.direct).toBeCloseTo(one.exposures[i].direct, MONEY_PLACES);
        expect(e.inside).toBeCloseTo(one.exposures[i].inside, MONEY_PLACES);
      });
    });
  }

  for (const one of example.shared) {
    it(`overlap: ${one.name}`, () => {
      expect(shared(one.one, one.other)).toBeCloseTo(one.result, PLACES);
    });
  }
});

const SPY = [
  { symbol: "NVDA", weight: 0.075 },
  { symbol: "AAPL", weight: 0.068 },
  { symbol: "MSFT", weight: 0.062 },
];

describe("reading a portfolio through its funds", () => {
  it("counts a share bought on its own and held again inside a fund once", () => {
    const got = lookThrough([{ symbol: "SPY", value: 1000 }, { symbol: "NVDA", value: 1000 }], { SPY });

    const nvda = got.exposures[0];
    expect(nvda.symbol).toBe("NVDA");
    expect(nvda.through).toBe("BOTH");
    // Not the 50% the position list suggests, and not 55% from counting the fund's slice twice.
    expect(nvda.share).toBeCloseTo(0.5375, PLACES);
  });

  it("does not read a fund nobody has loaded as one large company", () => {
    const got = lookThrough([{ symbol: "SPY", value: 9000 }, { symbol: "NVDA", value: 1000 }], { SPY: [] });

    expect(got.exposures.map((e) => e.symbol)).toEqual(["NVDA"]);
    expect(got.unattributed).toBeCloseTo(0.9, PLACES);
    expect(got.holdings.certain).toBe(false);
    expect(got.holdings.atLeast).toBeCloseTo(1, PLACES);
  });

  it("closes the range when a fund is fully known", () => {
    const whole = [{ symbol: "A", weight: 0.5 }, { symbol: "B", weight: 0.3 }, { symbol: "C", weight: 0.2 }];

    const got = lookThrough([{ symbol: "FUN", value: 1000 }], { FUN: whole });

    expect(got.holdings.certain).toBe(true);
    expect(got.holdings.atLeast).toBeCloseTo(1 / 0.38, PLACES);
  });

  it("holds the range open while any of the money is unaccounted for", () => {
    const got = lookThrough([{ symbol: "SPY", value: 1000 }], { SPY });

    expect(got.holdings.certain).toBe(false);
    expect(got.holdings.atMost).toBeGreaterThan(got.holdings.atLeast);
  });

  it("survives an empty account without dividing by zero", () => {
    const got = lookThrough([], {});

    expect(got.invested).toBe(0);
    expect(got.exposures).toEqual([]);
    expect(got.holdings.atMost).toBe(0);
  });

  it("never reports a fund as more than all of itself", () => {
    expect(covered([{ symbol: "A", weight: 0.8 }, { symbol: "B", weight: 0.9 }])).toBe(1);
    expect(covered([])).toBe(0);
    expect(covered(undefined)).toBe(0);
  });

  it("ranks the pair of funds that share most first", () => {
    const qqq = [{ symbol: "NVDA", weight: 0.09 }, { symbol: "AAPL", weight: 0.085 }];
    const bnd = [{ symbol: "NVDA", weight: 0.001 }];

    const got = lookThrough(
      [{ symbol: "SPY", value: 100 }, { symbol: "QQQ", value: 100 }, { symbol: "BND", value: 100 }],
      { SPY, QQQ: qqq, BND: bnd },
    );

    expect(got.overlaps.map((o) => [o.one, o.other])).toEqual([["SPY", "QQQ"], ["SPY", "BND"], ["QQQ", "BND"]]);
    expect(got.overlaps[0].atLeastShared).toBeCloseTo(0.143, PLACES);
  });
});

describe("the bound it promises", () => {
  /**
   * The interval is the claim this module makes, so it is tested by trying to break it: invent a
   * portfolio with money hidden inside a fund, quote the range before anything is known, then
   * reveal that money every which way and check the answer never escapes. Half the hidden money
   * lands on companies already held, which is the case a naive bound gets wrong.
   */
  it("contains every way the unseen money could fall", () => {
    let seed = 20261225;
    const random = () => {
      seed = (seed * 1103515245 + 12345) % 2147483648;
      return seed / 2147483648;
    };

    for (let trial = 0; trial < 400; trial++) {
      const visible = 1 + Math.floor(random() * 5);
      const positions = [];
      let total = 0;
      for (let i = 0; i < visible; i++) {
        const value = 1 + random() * 99;
        positions.push({ symbol: `C${i}`, value });
        total += value;
      }
      const unseen = random() * 0.9;
      positions.push({ symbol: "FUND", value: (total * unseen) / (1 - unseen) });
      const quoted = lookThrough(positions, { FUND: [] });

      for (let attempt = 0; attempt < 20; attempt++) {
        const pieces = 1 + Math.floor(random() * 20);
        const cut = Array.from({ length: pieces }, () => random());
        const sum = cut.reduce((a, b) => a + b, 0);
        const inside = cut.map((c, i) => ({
          symbol: random() < 0.5 ? `C${Math.floor(random() * visible)}` : `H${i}`,
          weight: c / sum,
        }));
        const revealed = lookThrough(positions, { FUND: inside });

        expect(revealed.holdings.certain).toBe(true);
        expect(revealed.holdings.atLeast).toBeGreaterThanOrEqual(quoted.holdings.atLeast - 1e-9);
        expect(revealed.holdings.atLeast).toBeLessThanOrEqual(quoted.holdings.atMost + 1e-9);
      }
    }
  });
});
