import { describe, expect, it } from "vitest";
import { overfitInWords, ruleInWords, timesInAHundred } from "./labWords";

describe("the strategy lab in words", () => {
  it("never rounds a chance to certainty", () => {
    expect(timesInAHundred(0.998)).toBe("more than 99 times in 100");
    expect(timesInAHundred(0.002)).toBe("fewer than 1 time in 100");
    expect(timesInAHundred(0.012)).toBe("1 time in 100");
    expect(timesInAHundred(1)).toBe("100 times in 100");
  });

  it("describes each kind of rule by its settings", () => {
    expect(ruleInWords({ family: "TREND", first: 20, second: 100, level: 0 })).toBe("Own it while its 20-day average is above its 100-day average");
    expect(ruleInWords({ family: "REVERSION", first: 20, second: 0, level: 1.5 })).toContain("1.5 standard deviations below its 20-day average");
    expect(ruleInWords({ family: "BREAKOUT", first: 60, second: 10, level: 0 })).toBe("Buy on a 60-day high, sell on a 10-day low");
  });

  it("does not call a crowd of equally good rules useless", () => {
    const figures = { probabilityPercent: 75, medianLearning: 6, medianAfter: 4.8 };
    expect(overfitInWords({ ...figures, lossPercent: 1 })).toContain("many of these settings did about equally well");
    expect(overfitInWords({ ...figures, lossPercent: 60 })).toContain("picking a rule out of a hat");
    expect(overfitInWords({ ...figures, probabilityPercent: 10, lossPercent: 1 })).toContain("stay in the better half");
  });
});
