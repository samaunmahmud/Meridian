// When the New York market trades: the same rules as the server's MarketCalendar, for the browser demo.
import { newYorkTime } from "../lib/marketDay";

const OPEN = 9 * 60 + 30;
const CLOSE = 16 * 60;
const EARLY_CLOSE = 13 * 60;
const MINUTE = 60000;

const pad = (n) => String(n).padStart(2, "0");
const iso = (date) => date.toISOString().slice(0, 10);
const day = (year, month, date) => new Date(Date.UTC(year, month - 1, date));
export const addDays = (date, n) => iso(new Date(Date.parse(date) + n * 24 * 60 * MINUTE));

const nth = (year, month, weekday, n) => day(year, month, 1 + ((weekday - day(year, month, 1).getUTCDay() + 7) % 7) + (n - 1) * 7);
const observed = (d) => new Date(d.getTime() + ({ 6: -1, 0: 1 }[d.getUTCDay()] ?? 0) * 24 * 60 * MINUTE);

function goodFriday(y) {
  const a = y % 19, b = Math.floor(y / 100), c = y % 100;
  const h = (19 * a + b - Math.floor(b / 4) - Math.floor((b - Math.floor((b + 8) / 25) + 1) / 3) + 15) % 30;
  const l = (32 + 2 * (b % 4) + 2 * Math.floor(c / 4) - h - (c % 4)) % 7;
  const n = h + l - 7 * Math.floor((a + 11 * h + 22 * l) / 451) + 114;
  return day(y, Math.floor(n / 31), (n % 31) + 1 - 2);
}

const holidays = new Map();
function holidaysIn(year) {
  if (!holidays.has(year)) {
    const newYear = day(year, 1, 1);
    const lastOfMay = day(year, 5, 31);
    holidays.set(year, new Set([
      ...(newYear.getUTCDay() === 6 ? [] : [observed(newYear)]),
      nth(year, 1, 1, 3), nth(year, 2, 1, 3), goodFriday(year),
      day(year, 5, 31 - ((lastOfMay.getUTCDay() + 6) % 7)),
      observed(day(year, 6, 19)), observed(day(year, 7, 4)), nth(year, 9, 1, 1), nth(year, 11, 4, 4), observed(day(year, 12, 25)),
    ].map(iso)));
  }
  return holidays.get(year);
}

export function isTradingDay(date) {
  const weekday = new Date(Date.parse(date)).getUTCDay();
  return weekday !== 0 && weekday !== 6 && !holidaysIn(Number(date.slice(0, 4))).has(date);
}

export function closeOf(date) {
  const year = Number(date.slice(0, 4));
  const july4 = day(year, 7, 4).getUTCDay();
  const early = date === addDays(iso(nth(year, 11, 4, 4)), 1) || date.endsWith("-12-24") || (date.endsWith("-07-03") && july4 !== 0 && july4 !== 6);
  return early ? EARLY_CLOSE : CLOSE;
}

/** The moment a New York clock shows this time on this date. */
export function newYorkInstant(date, minutes) {
  const guess = Date.parse(`${date}T${pad(Math.floor(minutes / 60))}:${pad(minutes % 60)}:00Z`) + 5 * 60 * MINUTE; // right in winter
  return guess - (newYorkTime(new Date(guess)).minutes - minutes) * MINUTE;
}

export const opensAt = (date) => newYorkInstant(date, OPEN);
export const closesAt = (date) => newYorkInstant(date, closeOf(date));
const step = (date, by) => {
  let next = addDays(date, by);
  while (!isTradingDay(next)) next = addDays(next, by);
  return next;
};
export const nextTradingDay = (date) => step(date, 1);

// Prices are read for thousands of moments, so the work for a day is done once.
const sessions = new Map();
function sessionOn(date) {
  if (!sessions.has(date)) sessions.set(date, isTradingDay(date) ? { from: opensAt(date), to: closesAt(date) } : null);
  return sessions.get(date);
}

export function marketStatus(at) {
  const { date } = newYorkTime(new Date(at));
  const session = sessionOn(date);
  if (session && at >= session.from && at < session.to) return { open: true, nextOpen: null, nextClose: new Date(session.to).toISOString() };
  const next = session && at < session.from ? session.from : opensAt(nextTradingDay(date));
  return { open: false, nextOpen: new Date(next).toISOString(), nextClose: null };
}

/** This moment while the market is open, otherwise the last close: when a stock's price last moved. */
export function lastTraded(at) {
  const { date } = newYorkTime(new Date(at));
  const session = sessionOn(date);
  if (session && at >= session.from) return Math.min(at, session.to);
  return sessionOn(step(date, -1)).to;
}

/** The close that today's change is measured from. */
export function previousClose(at) {
  const { date } = newYorkTime(new Date(lastTraded(at)));
  return sessionOn(step(date, -1)).to;
}
