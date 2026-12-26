// What a market order costs beyond the last traded price, by the same two models as the server's
// ExecutionCosts.java: the bid-ask spread of Corwin and Schultz (2012) from the daily high-low range,
// the volatility left in that range once the spread is out of it, and the square-root law for the
// impact of the order's own size. Both are tested against the same shared examples as the server.
import { priceAt } from "./prices";

export const IMPACT_Y = 0.7;
export const MAX_COST_FRACTION = 0.05;
export const MIN_SPREAD_FRACTION = 0.0001;
export const SPREAD_DAYS = 21;

const K = 3 - 2 * Math.sqrt(2);
const K2 = Math.sqrt(8 / Math.PI);
const DAY = 24 * 60 * 60 * 1000;
const money = (n) => Math.round(n * 10000) / 10000;
const up = (n) => Math.ceil(n * 10000 - 1e-9) / 10000;

const usable = (d) => d && d.high > 0 && d.low > 0 && d.high >= d.low && d.close > 0;

/** β and γ for each pair of days, the second shifted back by any overnight gap (the paper's §III.B). */
function pairs(days) {
  const out = [];
  for (let i = 1; i < (days?.length ?? 0); i++) {
    const first = days[i - 1];
    const second = days[i];
    if (!usable(first) || !usable(second)) continue;
    const shift = Math.max(first.close - second.high, 0) - Math.max(second.low - first.close, 0);
    const high = second.high + shift;
    const low = second.low + shift;
    if (low <= 0) continue;
    const beta = Math.log(first.high / first.low) ** 2 + Math.log(high / low) ** 2;
    const gamma = Math.log(Math.max(first.high, high) / Math.min(first.low, low)) ** 2;
    out.push({ beta, gamma });
  }
  return out;
}

/** The proportional spread, or null when there is no usable pair of days. */
export function spreadFrom(days) {
  const all = pairs(days);
  if (all.length === 0) return null;
  const total = all.reduce((sum, { beta, gamma }) => {
    const alpha = (Math.sqrt(2 * beta) - Math.sqrt(beta)) / K - Math.sqrt(gamma / K);
    return sum + Math.max((2 * (Math.exp(alpha) - 1)) / (1 + Math.exp(alpha)), 0);
  }, 0);
  return Math.round((total / all.length) * 1e8) / 1e8;
}

/** The daily volatility left in the same ranges once the spread is out of them. */
export function volatilityFrom(days) {
  const all = pairs(days);
  if (all.length === 0) return null;
  const total = all.reduce((sum, { beta, gamma }) => {
    const sigma = (Math.sqrt(beta / 2) - Math.sqrt(beta)) / (K2 * K) + Math.sqrt(gamma / (K2 * K2 * K));
    return sum + Math.max(sigma, 0);
  }, 0);
  return total / all.length;
}

/** The square-root law: Y·σ·√(Q/V) as a fraction of the price, or null without a σ or a volume. */
export function impactFraction(dailyVolatility, quantity, dayVolume) {
  if (!(dailyVolatility > 0) || !(dayVolume > 0) || !(quantity > 0)) return null;
  return Math.round(IMPACT_Y * dailyVolatility * Math.sqrt(quantity / dayVolume) * 1e8) / 1e8;
}

/** The price a market order of this size fills at, with the cost split into its two parts. */
export function executionCost(side, referencePrice, quantity, spread, dailyVolatility, dayVolume) {
  let halfSpread = spread == null ? null : Math.max(spread, MIN_SPREAD_FRACTION) / 2;
  let impact = impactFraction(dailyVolatility, quantity, dayVolume);
  let fraction = (halfSpread ?? 0) + (impact ?? 0);

  const capped = fraction > MAX_COST_FRACTION;
  if (capped) {
    const scale = MAX_COST_FRACTION / fraction;
    if (halfSpread != null) halfSpread *= scale;
    if (impact != null) impact *= scale;
    fraction = MAX_COST_FRACTION;
  }

  // Rounded away from the trader, never towards them, exactly as the server does it.
  const spreadCost = halfSpread == null ? 0 : up(referencePrice * halfSpread);
  const impactCost = impact == null ? 0 : up(referencePrice * impact);
  const totalCost = money(spreadCost + impactCost);
  const fillPrice = side === "BUY" ? money(referencePrice + totalCost) : Math.max(money(referencePrice - totalCost), 0.0001);
  const totalBps = referencePrice === 0 ? 0 : Math.round((totalCost / referencePrice) * 1e6) / 100;

  return { referencePrice, fillPrice, spreadCost, impactCost, totalCost, totalBps, capped, basis: basis(spread, halfSpread, impact, capped) };
}

function basis(spread, halfSpread, impact, capped) {
  if (halfSpread == null && impact == null) {
    return "No spread or volume history for this ticker yet, so this fills at the last traded price.";
  }
  let text =
    halfSpread == null
      ? "The spread could not be estimated from this ticker's history. "
      : spread != null && spread < MIN_SPREAD_FRACTION
        ? "The estimated spread was smaller than a basis point, so one basis point was used. "
        : "Half the spread estimated from this ticker's daily high and low range. ";
  text +=
    impact == null
      ? "The feed reports no volume for it, so the impact of the order's size is not included."
      : "Plus the square-root law for an order this size against the day's volume.";
  if (capped) text += ` The estimate was capped at ${MAX_COST_FRACTION * 100}% of the price.`;
  return text;
}

// The demo's prices are a function of time, so a day's range is read off that function rather than
// recorded: eight samples through the trading day, which is as much of a high and low as made-up
// prices can honestly claim. The volume is the demo's own invention, as the prices are.
const SAMPLES = 8;
const DEMO_VOLUME = { NVDA: 240e6, AAPL: 52e6, MSFT: 21e6, AMZN: 41e6, TSLA: 95e6, JPM: 9e6, KO: 14e6, SPY: 78e6, BTC: 31e3, ETH: 220e3 };

/** The last `count` trading days of the demo's own prices, oldest first. */
export function demoDays(symbol, at, count = SPREAD_DAYS) {
  const days = [];
  for (let back = count - 1; back >= 0; back--) {
    const noon = new Date(at - back * DAY);
    noon.setUTCHours(14, 30, 0, 0);
    let high = -Infinity;
    let low = Infinity;
    let close = null;
    for (let s = 0; s < SAMPLES; s++) {
      const price = priceAt(symbol, noon.getTime() + s * ((6.5 * 60 * 60 * 1000) / (SAMPLES - 1)));
      if (price == null) continue;
      high = Math.max(high, price);
      low = Math.min(low, price);
      close = price;
    }
    if (close != null) days.push({ day: noon.toISOString().slice(0, 10), high: money(high), low: money(low), close: money(close) });
  }
  return days;
}

export function demoVolume(symbol) {
  return DEMO_VOLUME[symbol] ?? null;
}

/** Everything the order ticket shows, for one symbol and size. */
export function demoEstimate(symbol, side, quantity, at, referencePrice) {
  const days = demoDays(symbol, at);
  const volume = demoVolume(symbol);
  const cost = executionCost(side, referencePrice, quantity, spreadFrom(days), volatilityFrom(days), volume);
  return {
    symbol,
    side,
    quantity,
    referencePrice: cost.referencePrice,
    estimatedFill: cost.fillPrice,
    spreadCost: cost.spreadCost,
    impactCost: cost.impactCost,
    totalCost: cost.totalCost,
    totalForOrder: money(cost.totalCost * quantity),
    totalBps: cost.totalBps,
    basis: cost.basis,
    daysOfHistory: days.length,
    dayVolume: volume,
  };
}
