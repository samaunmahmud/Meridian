import { describe, expect, it } from "vitest";
import { duration, newYorkTime, SKIES, skyAt, sunAt, todaysSession } from "./marketDay";

const at = (iso) => new Date(iso);

describe("the New York clock", () => {
  it("follows New York through summer and winter time", () => {
    expect(newYorkTime(at("2026-07-01T13:30:00Z")).minutes).toBe(570); // EDT
    expect(newYorkTime(at("2026-12-22T14:30:00Z")).minutes).toBe(570); // EST
  });

  it("knows it can still be yesterday there", () => {
    expect(newYorkTime(at("2026-12-22T02:45:00Z"))).toEqual({ minutes: 21 * 60 + 45, date: "2026-12-21", weekend: false });
  });

  it("puts the sun highest at noon and on the horizon at 6 and 18", () => {
    expect(sunAt(720)).toEqual({ x: 500, y: 22 });
    expect(sunAt(360).y).toBeCloseTo(100);
    expect(sunAt(1080).y).toBeCloseTo(100);
  });

  it.each([[0, "night"], [299, "night"], [300, "dawn"], [480, "day"], [1019, "day"], [1020, "dusk"], [1200, "night"]])("%i minutes in is %s", (m, sky) =>
    expect(skyAt(m)).toBe(sky));
});

describe("today's session", () => {
  it("is ahead before the open", () => {
    const s = todaysSession({ open: false, nextOpen: "2026-12-22T14:30:00Z" }, at("2026-12-22T11:00:00Z"));
    expect(s.opensAt.toISOString()).toBe("2026-12-22T14:30:00.000Z");
    expect(s.closesAt.toISOString()).toBe("2026-12-22T21:00:00.000Z");
  });

  it("ends early when the server says so", () => {
    // The day before Christmas closes at 13:00.
    expect(todaysSession({ open: true, nextClose: "2026-12-24T18:00:00Z" }, at("2026-12-24T15:00:00Z")).close).toBe(13 * 60);
  });

  it("is behind after the close", () => {
    expect(todaysSession({ open: false, nextOpen: "2026-12-23T14:30:00Z" }, at("2026-12-22T22:00:00Z"))).not.toBeNull();
  });

  it("doesn't exist at a weekend or on a holiday", () => {
    expect(todaysSession({ open: false, nextOpen: "2026-12-28T14:30:00Z" }, at("2026-12-26T22:00:00Z"))).toBeNull();
    expect(todaysSession({ open: false, nextOpen: "2026-12-28T14:30:00Z" }, at("2026-12-25T15:00:00Z"))).toBeNull();
  });
});

it.each([[45, "45 min"], [60, "1 h"], [192, "3 h 12 min"], [0, "1 min"], [1440, "1 day"], [3120, "2 days 4 h"]])("%i minutes reads %s", (m, text) =>
  expect(duration(m * 60000)).toBe(text));

// WCAG AA for text, on the lightest and darkest parts of every sky.
const luminance = (hex) => {
  const [r, g, b] = [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16) / 255).map((v) => (v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4));
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
};
it.each(Object.entries(SKIES))("white text is readable on the %s sky", (_name, stops) => {
  for (const stop of stops) expect(1.05 / (luminance(stop) + 0.05)).toBeGreaterThanOrEqual(4.5);
});
