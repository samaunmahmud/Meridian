// The trading day as New York sees it: where the clock is, what the sky looks like, and how long until the
// market opens or closes. Opening and closing times come from the server, which knows the holidays.

const OPEN = 9 * 60 + 30;
const CLOSE = 16 * 60;
const DAY = 24 * 60;

const newYork = new Intl.DateTimeFormat("en-US", {
  timeZone: "America/New_York", hourCycle: "h23", weekday: "short", year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit",
});

/** { minutes since midnight, date, weekend } on a New York wall clock. */
export function newYorkTime(date) {
  const p = Object.fromEntries(newYork.formatToParts(date).map(({ type, value }) => [type, value]));
  return { minutes: Number(p.hour) * 60 + Number(p.minute), date: `${p.year}-${p.month}-${p.day}`, weekend: p.weekday === "Sat" || p.weekday === "Sun" };
}

// Top and bottom of the sky. White text has to stay readable on every one (marketDay.test.js checks).
export const SKIES = {
  night: ["#0a0d2e", "#1f2468"],
  dawn: ["#35246e", "#a33d4c"],
  day: ["#0b3f94", "#1c6bc4"],
  dusk: ["#2a1b5e", "#8d3660"],
};

export function skyAt(minutes) {
  if (minutes < 5 * 60 || minutes >= 20 * 60) return "night";
  if (minutes < 8 * 60) return "dawn";
  return minutes < 17 * 60 ? "day" : "dusk";
}

/** Where the sun is at a time of day, in a 1000 x 200 box: highest at noon, on the horizon at 6 and 18. */
export function sunAt(minutes) {
  return { x: (minutes / DAY) * 1000, y: 100 + 78 * Math.cos((minutes / DAY) * 2 * Math.PI) };
}

/** The sun's path between two times, as an SVG path. */
export function sunPath(from, to) {
  const steps = Math.max(1, Math.ceil((to - from) / 15));
  return Array.from({ length: steps + 1 }, (_, i) => {
    const { x, y } = sunAt(from + ((to - from) * i) / steps);
    return `${i ? "L" : "M"}${x.toFixed(1)} ${y.toFixed(1)}`;
  }).join("");
}

/** "3 h 12 min", "45 min", or "2 days 4 h" for a weekend. */
export function duration(ms) {
  const minutes = Math.max(1, Math.round(ms / 60000));
  const [days, hours, mins] = [Math.floor(minutes / DAY), Math.floor((minutes % DAY) / 60), minutes % 60];
  if (days) return `${days} ${days === 1 ? "day" : "days"}${hours ? ` ${hours} h` : ""}`;
  return [hours && `${hours} h`, mins && `${mins} min`].filter(Boolean).join(" ");
}

/**
 * Today's session on the New York clock, or null when stocks don't trade today.
 * `stocks` is GET /market/status's { open, nextOpen, nextClose }.
 */
export function todaysSession(stocks, now) {
  const today = newYorkTime(now);
  const at = (minutes) => new Date(now.getTime() + (minutes - today.minutes) * 60000);
  const session = (close) => ({ open: OPEN, close, opensAt: at(OPEN), closesAt: at(close) });
  if (stocks.open) return session(stocks.nextClose ? newYorkTime(new Date(stocks.nextClose)).minutes : CLOSE);
  const opensToday = stocks.nextOpen && newYorkTime(new Date(stocks.nextOpen)).date === today.date;
  const alreadyClosed = !today.weekend && today.minutes >= CLOSE;
  return opensToday || alreadyClosed ? session(CLOSE) : null;
}
