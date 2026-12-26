// What the trader's own record says about how they trade.
//
// A port of the backend's TradingMirror and Stats, kept honest by the same worked example:
// meridian-backend/src/test/resources/trading-mirror-example.json, which the test here reads.
// Its expected figures came from a separate Python implementation using statsmodels and SciPy,
// so neither port is marking its own homework.
//
// The habit measured is the disposition effect: selling winners early and holding losers long.
// Shefrin and Statman named it in 1985; Odean measured it across 10,000 brokerage accounts in
// 1998 and put the ratio at 1.51.

/** Below this many closed positions nothing is claimed at all. */
export const MIN_CLOSED = 10;

/** Below this many sale days the disposition ratio is not reported. */
export const MIN_SALE_DAYS = 5;

/** Trading days used for the "what happened next" comparison, about three months. */
export const FOLLOW_UP_DAYS = 63;

/** What a simulator cannot measure, said every time rather than buried in a footnote. */
export const LIMITATION =
  "A paper account cannot make a loss hurt, and the habits below are the ones that get worse when it" +
  " does. Read these as the floor of what you would do with real money, not the ceiling.";

// ---------------------------------------------------------------- statistics

/** Abramowitz and Stegun 7.1.26: absolute error about 1.5e-7, which is all a p-value here needs. */
export function normalCdf(x) {
  const sign = Math.sign(x);
  const z = Math.abs(x) / Math.SQRT2;
  const t = 1 / (1 + 0.3275911 * z);
  const y =
    1 -
    ((((1.061405429 * t - 1.453152027) * t + 1.421413741) * t - 0.284496736) * t + 0.254829592) *
      t *
      Math.exp(-z * z);
  return 0.5 * (1 + sign * y);
}

/** Two-sided two-proportion z-test, pooled. */
export function twoProportions(successesA, totalA, successesB, totalB) {
  if (totalA <= 0 || totalB <= 0) return { statistic: 0, pValue: 1, significant: false };
  const pA = successesA / totalA;
  const pB = successesB / totalB;
  const pooled = (successesA + successesB) / (totalA + totalB);
  const se = Math.sqrt(pooled * (1 - pooled) * (1 / totalA + 1 / totalB));
  if (se === 0) return { statistic: 0, pValue: 1, significant: false };
  const z = (pA - pB) / se;
  const p = 2 * (1 - normalCdf(Math.abs(z)));
  return { statistic: z, pValue: p, significant: p < 0.05 };
}

/** Two-sided Mann-Whitney U with SciPy's tie and continuity corrections. */
export function mannWhitney(a, b) {
  if (a.length === 0 || b.length === 0) return { statistic: 0, pValue: 1, significant: false };
  const all = [...a, ...b];
  const ranks = rank(all);
  const rankSumA = ranks.slice(0, a.length).reduce((t, r) => t + r, 0);
  const u = rankSumA - (a.length * (a.length + 1)) / 2;
  const mean = (a.length * b.length) / 2;
  const size = a.length + b.length;
  const variance = ((a.length * b.length) / 12) * (size + 1 - tieCorrection(all) / (size * (size - 1)));
  if (variance <= 0) return { statistic: u, pValue: 1, significant: false };
  // Half a unit off the distance: a discrete U read off a continuous normal.
  const z = Math.max(0, Math.abs(u - mean) - 0.5) / Math.sqrt(variance);
  const p = Math.min(1, 2 * (1 - normalCdf(z)));
  return { statistic: u, pValue: p, significant: p < 0.05 };
}

function rank(values) {
  const order = values.map((v, i) => i).sort((x, y) => values[x] - values[y]);
  const ranks = new Array(values.length);
  let i = 0;
  while (i < values.length) {
    let j = i;
    while (j + 1 < values.length && values[order[j + 1]] === values[order[i]]) j++;
    const shared = (i + j) / 2 + 1;
    for (let k = i; k <= j; k++) ranks[order[k]] = shared;
    i = j + 1;
  }
  return ranks;
}

function tieCorrection(values) {
  const sorted = [...values].sort((x, y) => x - y);
  let total = 0;
  let i = 0;
  while (i < sorted.length) {
    let j = i;
    while (j + 1 < sorted.length && sorted[j + 1] === sorted[i]) j++;
    const tied = j - i + 1;
    total += tied ** 3 - tied;
    i = j + 1;
  }
  return total;
}

export function median(values) {
  if (values.length === 0) return NaN;
  const sorted = [...values].sort((x, y) => x - y);
  const middle = Math.floor(sorted.length / 2);
  return sorted.length % 2 === 1 ? sorted[middle] : (sorted[middle - 1] + sorted[middle]) / 2;
}

const mean = (values) => (values.length === 0 ? NaN : values.reduce((t, v) => t + v, 0) / values.length);

// ---------------------------------------------------------------- the words
//
// The same sentences the backend writes, because the demo shows the same panel. Kept next to the
// arithmetic so a change to one is a change to both in the same file.

const pct = (v) => (Number.isNaN(v) ? "an unknown amount" : `${v >= 0 ? "+" : ""}${(v * 100).toFixed(1)}%`);
const p = (v) => (v < 0.001 ? "<0.001" : v.toFixed(3));
const hoursWord = (v) => (Number.isNaN(v) ? "an unknown time" : v < 48 ? `${Math.round(v)} hours` : `${Math.round(v / HOURS_PER_DAY)} days`);

function dispositionSummary(d) {
  if (d.saleDays < MIN_SALE_DAYS || d.gainsAvailable === 0 || d.lossesAvailable === 0) {
    return "Not enough selling yet to tell. This needs days where you had both a gain and a loss sitting in the account and chose between them.";
  }
  if (Number.isNaN(d.ratio)) {
    return "On the days you sold, you never took a loss, so there is no ratio to give \u2014 only the observation itself, which is the stronger version of the same habit.";
  }
  const rates = `you took ${Math.round(d.pgr * 100)}% of the gains available to you and ${Math.round(d.plr * 100)}% of the losses`;
  const size = d.ratio.toFixed(2);
  if (!d.test.significant) {
    return `Over ${d.saleDays} selling days, ${rates} \u2014 a ratio of ${size}. On this much trading that gap could be chance (p = ${p(d.test.pValue)}), so treat it as something to watch rather than something you do.`;
  }
  if (d.ratio > 1) {
    return `Over ${d.saleDays} selling days, ${rates}. You realise a gain ${size} times as readily as a loss (p = ${p(d.test.pValue)}). Odean found 1.51 across 10,000 real brokerage accounts, so this is the ordinary human direction \u2014 which is exactly why it costs most people money.`;
  }
  return `Over ${d.saleDays} selling days, ${rates}. You cut losses more readily than you take gains (ratio ${size}, p = ${p(d.test.pValue)}), which is the opposite of the usual bias. Worth checking you are not cutting good positions too early.`;
}

function holdSummary(h) {
  if (h.winners < 3 || h.losers < 3) return "Too few closed positions on one side to compare holding times.";
  const held = `you held winners ${hoursWord(h.medianWinnerHours)} and losers ${hoursWord(h.medianLoserHours)}, at the middle of each`;
  const total = h.winners + h.losers;
  if (!h.test.significant) {
    return `Across ${total} closed positions, ${held}. That difference is within what chance would produce (p = ${p(h.test.pValue)}).`;
  }
  if (h.ratio > 1) {
    return `Across ${total} closed positions, ${held} \u2014 losers ${h.ratio.toFixed(1)} times as long (p = ${p(h.test.pValue)}). Holding a loser keeps the verdict open; selling it settles it. That is the whole mechanism, and it is why the gap shows up in the record before you notice it.`;
  }
  return `Across ${total} closed positions, ${held}. You give winners the longer run, which is the right way round (p = ${p(h.test.pValue)}).`;
}

function nextSummary(n) {
  if (n.soldWinners < 3 || n.keptLosers < 3 || Number.isNaN(n.cost)) {
    return "Not enough history after your trades yet to say what the ones you sold did next.";
  }
  const both = `the winners you sold went on to make ${pct(n.soldWinnersReturn)} over the next three months, and the losers you kept ${pct(n.keptLosersReturn)}`;
  return n.cost > 0
    ? `${both}. The gap is ${pct(n.cost)}: that is what this habit was worth, on these positions, over this stretch. Odean found the same direction across 10,000 accounts.`
    : `${both}. This time the ones you kept did better, so the habit did not cost you here. One stretch is not a verdict either way.`;
}

function activitySummary(a) {
  if (a.fills === 0) return "No trades yet, so there is nothing to compare against sitting still.";
  let said = `You have made ${a.fills} trades, about ${Math.round(a.tradesPerMonth)} trades a month, turning the account over ${a.turnover.toFixed(1)} times a year.`;
  if (a.turnover > 2) {
    said += " Trading frequency is the strongest single predictor of underperformance in the literature: the households that turn over most lag buy-and-hold by several points a year before costs.";
  }
  if (a.firstBasketHeld !== null) {
    said += ` The first basket you bought, left alone, would be ${pct(a.firstBasketHeld)} by now.`;
  }
  return said;
}

function headlineOf(closed, d, h, n) {
  if (closed < MIN_CLOSED) {
    return `You have closed ${closed} ${closed === 1 ? "position" : "positions"}. It takes about ${MIN_CLOSED} before a pattern can be told from a run of luck, so there is nothing here worth acting on yet.`;
  }
  const found = [];
  if (d.test.significant && d.ratio > 1) found.push("you take gains more readily than losses");
  if (h.test.significant && h.ratio > 1) found.push("you hold losers longer than winners");
  if (!Number.isNaN(n.cost) && n.cost > 0 && n.soldWinners >= 3 && n.keptLosers >= 3) {
    found.push("the ones you sold went on to beat the ones you kept");
  }
  if (found.length === 0) {
    return `Across ${closed} closed positions, nothing in your record stands out as the disposition effect. That is worth knowing: most people's record does.`;
  }
  const what = found.length === 1 ? found[0] : `${found.slice(0, -1).join("; ")}; and ${found[found.length - 1]}`;
  const named =
    found.length >= 2
      ? " Taking gains readily and holding losses are the two halves of the disposition effect, the most reliably documented mistake in retail trading."
      : " That is one half of the disposition effect, the most reliably documented mistake in retail trading.";
  return `Across ${closed} closed positions, ${what}.${named}`;
}

// ---------------------------------------------------------------- the engine

const dayOf = (fill) => fill.at.slice(0, 10);
const HOURS_PER_DAY = 24;

/** The close on that day, or the last one before it. Null when there is nothing to go on. */
export function priceOn(closes, symbol, day) {
  const series = closes[symbol];
  if (!series) return null;
  const days = Object.keys(series).sort();
  let found = null;
  for (const d of days) {
    if (d <= day) found = d;
    else break;
  }
  return found === null ? null : series[found];
}

/** The return over the next n recorded days, or null when there are not that many. */
export function returnOver(closes, symbol, from, days) {
  const series = closes[symbol];
  if (!series) return null;
  const all = Object.keys(series).sort();
  let start = -1;
  for (let i = 0; i < all.length; i++) if (all[i] <= from) start = i;
  if (start < 0 || series[all[start]] <= 0) return null;
  const after = all.slice(start + 1);
  if (after.length < days) return null;
  return series[after[days - 1]] / series[all[start]] - 1;
}

/** Matches sells to buys oldest first, which is how a holding period works. */
export function match(fills) {
  const open = {};
  const closed = [];
  for (const fill of fills) {
    const lots = (open[fill.symbol] ??= []);
    if (fill.buy) {
      lots.push({ quantity: fill.quantity, price: fill.price, at: fill.at });
      continue;
    }
    let left = fill.quantity;
    while (left > 1e-9 && lots.length > 0) {
      const lot = lots[0];
      const taken = Math.min(left, lot.quantity);
      closed.push({ symbol: fill.symbol, bought: lot.at, sold: fill.at, quantity: taken, buyPrice: lot.price, sellPrice: fill.price });
      lot.quantity -= taken;
      left -= taken;
      if (lot.quantity <= 1e-9) lots.shift();
    }
    // A sell with nothing open behind it is a short or a gap in the log, not a closed lot.
  }
  return closed;
}

/** Odean's two rates: what was taken out of what was there to take. */
export function disposition(fills, closes) {
  const book = {};
  let gainsRealised = 0;
  let gainsPaper = 0;
  let lossesRealised = 0;
  let lossesPaper = 0;
  let saleDays = 0;

  const byDay = new Map();
  for (const fill of fills) {
    const day = dayOf(fill);
    if (!byDay.has(day)) byDay.set(day, []);
    byDay.get(day).push(fill);
  }
  for (const day of [...byDay.keys()].sort()) {
    const today = byDay.get(day);
    if (today.some((f) => !f.buy)) {
      saleDays++;
      for (const fill of today) {
        if (fill.buy) continue;
        const held = book[fill.symbol];
        if (!held || held.quantity <= 1e-9) continue;
        if (fill.price > held.cost) gainsRealised++;
        else if (fill.price < held.cost) lossesRealised++;
      }
      const soldToday = new Set(today.filter((f) => !f.buy).map((f) => f.symbol));
      for (const [symbol, held] of Object.entries(book)) {
        if (held.quantity <= 1e-9 || soldToday.has(symbol)) continue;
        const price = priceOn(closes, symbol, day);
        if (price === null) continue; // no price, so no way to know; not counted either way
        if (price > held.cost) gainsPaper++;
        else if (price < held.cost) lossesPaper++;
      }
    }
    for (const fill of today) {
      const held = (book[fill.symbol] ??= { quantity: 0, cost: 0 });
      if (fill.buy) {
        held.cost = (held.cost * held.quantity + fill.price * fill.quantity) / (held.quantity + fill.quantity);
        held.quantity += fill.quantity;
      } else {
        held.quantity = Math.max(0, held.quantity - fill.quantity);
        if (held.quantity <= 1e-9) held.cost = 0;
      }
    }
  }

  const gainsAvailable = gainsRealised + gainsPaper;
  const lossesAvailable = lossesRealised + lossesPaper;
  const pgr = gainsAvailable === 0 ? NaN : gainsRealised / gainsAvailable;
  const plr = lossesAvailable === 0 ? NaN : lossesRealised / lossesAvailable;
  const ratio = Number.isNaN(pgr) || Number.isNaN(plr) || plr === 0 ? NaN : pgr / plr;
  const test = twoProportions(gainsRealised, gainsAvailable, lossesRealised, lossesAvailable);
  return { gainsRealised, gainsAvailable, lossesRealised, lossesAvailable, pgr, plr, ratio, saleDays, test };
}

export function holdTimes(closed) {
  const hours = (lot) => (Date.parse(lot.sold) - Date.parse(lot.bought)) / 3_600_000;
  const winners = closed.filter((c) => c.sellPrice > c.buyPrice).map(hours);
  const losers = closed.filter((c) => c.sellPrice <= c.buyPrice).map(hours);
  const medianWinnerHours = median(winners);
  const medianLoserHours = median(losers);
  return {
    winners: winners.length,
    losers: losers.length,
    medianWinnerHours,
    medianLoserHours,
    ratio: medianWinnerHours > 0 ? medianLoserHours / medianWinnerHours : NaN,
    test: mannWhitney(winners, losers),
  };
}

export function whatHappenedNext(fills, closes) {
  const book = {};
  const soldWinners = [];
  for (const fill of fills) {
    const held = (book[fill.symbol] ??= { quantity: 0, cost: 0 });
    if (fill.buy) {
      held.cost = (held.cost * held.quantity + fill.price * fill.quantity) / (held.quantity + fill.quantity);
      held.quantity += fill.quantity;
      continue;
    }
    if (held.quantity > 1e-9 && fill.price > held.cost) {
      const after = returnOver(closes, fill.symbol, dayOf(fill), FOLLOW_UP_DAYS);
      if (after !== null) soldWinners.push(after);
    }
    held.quantity = Math.max(0, held.quantity - fill.quantity);
    if (held.quantity <= 1e-9) held.cost = 0;
  }
  const keptLosers = [];
  if (fills.length > 0) {
    const last = dayOf(fills[fills.length - 1]);
    for (const [symbol, held] of Object.entries(book)) {
      if (held.quantity <= 1e-9) continue;
      const price = priceOn(closes, symbol, last);
      if (price === null || price >= held.cost) continue;
      const after = returnOver(closes, symbol, last, FOLLOW_UP_DAYS);
      if (after !== null) keptLosers.push(after);
    }
  }
  const soldWinnersReturn = mean(soldWinners);
  const keptLosersReturn = mean(keptLosers);
  return {
    soldWinners: soldWinners.length,
    keptLosers: keptLosers.length,
    soldWinnersReturn,
    keptLosersReturn,
    cost: Number.isNaN(soldWinnersReturn) || Number.isNaN(keptLosersReturn) ? NaN : soldWinnersReturn - keptLosersReturn,
    days: FOLLOW_UP_DAYS,
  };
}

export function activity(fills, closes) {
  if (fills.length === 0) {
    return { fills: 0, daysActive: 0, tradesPerMonth: 0, turnover: 0, firstBasketHeld: null };
  }
  const first = dayOf(fills[0]);
  const last = dayOf(fills[fills.length - 1]);
  const daysActive = Math.max(1, Math.round((Date.parse(last) - Date.parse(first)) / 86_400_000) + 1);
  const traded = fills.reduce((t, f) => t + f.quantity * f.price, 0);
  const bought = fills.filter((f) => f.buy).reduce((t, f) => t + f.quantity * f.price, 0);
  const turnover = bought <= 0 ? 0 : (traded / bought) * (365 / daysActive);

  let cost = 0;
  let now = 0;
  for (const fill of fills) {
    if (dayOf(fill) !== first || !fill.buy) continue;
    const price = priceOn(closes, fill.symbol, last);
    if (price === null) {
      cost = 0;
      break;
    }
    cost += fill.quantity * fill.price;
    now += fill.quantity * price;
  }
  return {
    fills: fills.length,
    daysActive,
    tradesPerMonth: fills.length / Math.max(daysActive / 30.44, 1e-9),
    turnover,
    firstBasketHeld: cost > 0 ? now / cost - 1 : null,
  };
}

/** The reference figure from Odean (1998), across 10,000 US brokerage accounts. */
export const ODEAN_RATIO = 1.51;

/** A figure that could not be worked out goes out as null, never as nought. */
const number = (v) => (v === null || Number.isNaN(v) || !Number.isFinite(v) ? null : v);

/** Everything the mirror shows, in exactly the shape the API sends it. */
export function mirror(fills, closes) {
  const sorted = [...fills].sort((a, b) => Date.parse(a.at) - Date.parse(b.at));
  const closedLots = match(sorted);
  const d = disposition(sorted, closes);
  const h = holdTimes(closedLots);
  const n = whatHappenedNext(sorted, closes);
  const a = activity(sorted, closes);
  return {
    closedPositions: closedLots.length,
    headline: headlineOf(closedLots.length, d, h, n),
    disposition: {
      gainsRealised: d.gainsRealised,
      gainsAvailable: d.gainsAvailable,
      lossesRealised: d.lossesRealised,
      lossesAvailable: d.lossesAvailable,
      pgr: number(d.pgr),
      plr: number(d.plr),
      ratio: number(d.ratio),
      saleDays: d.saleDays,
      pValue: d.test.pValue,
      significant: d.test.significant,
      reference: ODEAN_RATIO,
      summary: dispositionSummary(d),
    },
    holdTimes: {
      winners: h.winners,
      losers: h.losers,
      medianWinnerHours: number(h.medianWinnerHours),
      medianLoserHours: number(h.medianLoserHours),
      ratio: number(h.ratio),
      pValue: h.test.pValue,
      significant: h.test.significant,
      summary: holdSummary(h),
    },
    whatHappenedNext: {
      soldWinners: n.soldWinners,
      keptLosers: n.keptLosers,
      soldWinnersReturn: number(n.soldWinnersReturn),
      keptLosersReturn: number(n.keptLosersReturn),
      cost: number(n.cost),
      days: n.days,
      summary: nextSummary(n),
    },
    activity: {
      fills: a.fills,
      daysActive: a.daysActive,
      tradesPerMonth: a.tradesPerMonth,
      turnover: a.turnover,
      firstBasketHeld: number(a.firstBasketHeld),
      summary: activitySummary(a),
    },
    limitation: LIMITATION,
  };
}
