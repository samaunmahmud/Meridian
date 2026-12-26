// Made-up prices for the browser demo. A price is a function of time and nothing else, so a chart, an old
// trade and the live ticker can never disagree, and a reload shows the same past.
import { lastTraded } from "./calendar";

const DAY = 24 * 60 * 60 * 1000;
const START = Date.UTC(2024, 0, 1);

// [symbol, name, exchange, asset type, price at the start, growth a year, how much it moves, how much of that is the market]
const LISTED = [
  ["NVDA", "NVIDIA", "NASDAQ", "STOCK", 96, 0.26, 0.24, 0.75],
  ["AAPL", "Apple", "NASDAQ", "STOCK", 184, 0.12, 0.13, 0.7],
  ["MSFT", "Microsoft", "NASDAQ", "STOCK", 372, 0.13, 0.12, 0.75],
  ["AMZN", "Amazon", "NASDAQ", "STOCK", 151, 0.16, 0.16, 0.7],
  ["TSLA", "Tesla", "NASDAQ", "STOCK", 248, 0.06, 0.3, 0.55],
  ["JPM", "JPMorgan Chase", "NYSE", "STOCK", 170, 0.17, 0.12, 0.6],
  ["KO", "Coca-Cola", "NYSE", "STOCK", 59, 0.05, 0.07, 0.35],
  ["SPY", "S&P 500 ETF", "NYSE", "STOCK", 475, 0.12, 0.08, 1],
  ["BTC", "Bitcoin", "CRYPTO", "CRYPTO", 44000, 0.24, 0.26, 0.25],
  ["ETH", "Ethereum", "CRYPTO", "CRYPTO", 2350, 0.12, 0.32, 0.25],
];
export const TICKERS = LISTED.map(([symbol, name, exchange, assetType]) => ({ symbol, name, exchange, assetType }));

// Which of the above are baskets rather than companies.
export const FUNDS = new Set(["SPY"]);

// What is inside each fund, as a share of it. Made up like every other number in this demo, and
// deliberately partial: a real provider publishes the top holdings and not the long tail, and the
// gap that leaves is the thing the look-through has to be honest about. These weights come to 0.26,
// so roughly three quarters of the fund is money the demo cannot see into -- which is why the
// effective-holdings figure it shows is a range rather than a number.
export const CONSTITUENTS = {
  SPY: [
    { symbol: "NVDA", weight: 0.075 },
    { symbol: "AAPL", weight: 0.068 },
    { symbol: "MSFT", weight: 0.062 },
    { symbol: "AMZN", weight: 0.04 },
    { symbol: "JPM", weight: 0.015 },
  ],
};
export const PUBLISHED_ON = "2026-11-28";
const bySymbol = new Map(LISTED.map(([symbol, , , type, base, growth, swing, market], i) => [symbol, { type, base, growth, swing, market, seed: i + 1 }]));

/** -1 to 1, always the same for the same two whole numbers. */
function hash(seed, n) {
  let h = Math.imul(seed ^ 0x9e3779b9, 0x85ebca6b) ^ Math.imul(n | 0, 0xc2b2ae35);
  h = Math.imul(h ^ (h >>> 15), 0x2c1b3c6d);
  h = Math.imul(h ^ (h >>> 12), 0x297a2d39);
  return ((h ^ (h >>> 15)) >>> 0) / 2147483648 - 1;
}

/** A smooth wander between the hashes. */
function wander(seed, x) {
  const n = Math.floor(x);
  const t = x - n;
  const ease = t * t * (3 - 2 * t);
  return hash(seed, n) * (1 - ease) + hash(seed, n + 1) * ease;
}

// Slow waves for the shape of a year, quick ones for the shape of a minute: [days, size].
const WAVES = [[140, 1], [41, 0.5], [13, 0.28], [4.3, 0.16], [1.3, 0.1], [0.31, 0.045], [0.06, 0.018], [0.008, 0.007], [0.0006, 0.0025]];
const path = (seed, days) => WAVES.reduce((sum, [length, size], i) => sum + size * wander(seed * 31 + i, days / length), 0);

/** The price at a moment. Stocks hold their last price while the market is closed. */
export function priceAt(symbol, at) {
  const { type, base, growth, swing, market, seed } = bySymbol.get(symbol);
  const days = ((type === "STOCK" ? lastTraded(at) : at) - START) / DAY;
  const move = market * path(99, days) + (symbol === "SPY" ? 0 : (1 - market) * 1.4 * path(seed, days));
  return Math.round(base * Math.exp((growth * days) / 365 + swing * move) * 100) / 100;
}
