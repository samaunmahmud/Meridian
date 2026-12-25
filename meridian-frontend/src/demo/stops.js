// Whether a stop is inside the share's own ordinary movement. A port of the backend's
// service/stops/StopDistance.java; both test suites read the same fixture for the closed form,
// so the two cannot drift.

const TRADING_DAYS = 252;
export const MIN_BARS = 60;
export const ATR_DAYS = 14;

/** Abramowitz and Stegun 7.1.26, good to about 1.5e-7 absolute. */
function erf(x) {
  const sign = Math.sign(x);
  const a = Math.abs(x);
  const t = 1 / (1 + 0.3275911 * a);
  const y = 1 - (((((1.061405429 * t - 1.453152027) * t + 1.421413741) * t - 0.284496736) * t) + 0.254829592) * t * Math.exp(-a * a);
  return sign * y;
}

export function normalCdf(z) {
  return 0.5 * (1 + erf(z / Math.SQRT2));
}

export function standardDeviation(values) {
  if (values.length < 2) return NaN;
  const mean = values.reduce((sum, x) => sum + x, 0) / values.length;
  const sum = values.reduce((total, x) => total + (x - mean) ** 2, 0);
  // Sample standard deviation: the mean was estimated from the same data.
  return Math.sqrt(sum / (values.length - 1));
}

/**
 * The chance a driftless random walk ever touches a barrier that far below, within the window.
 *
 * "Ever touches" rather than "ends below" — a stop does not care where the price finishes, only
 * whether it was ever reached, and the two differ by a factor of two. The barrier is measured in
 * logs, because a 10% fall is log(0.9) = -0.105, not -0.10.
 */
export function touchChance(dropFraction, dailySigma, days) {
  if (dropFraction <= 0) return 1;
  if (!(dailySigma > 0) || days <= 0 || Number.isNaN(dailySigma)) return NaN;
  const barrier = -Math.log(1 - Math.min(dropFraction, 0.999999));
  return Math.min(1, 2 * normalCdf(-barrier / (dailySigma * Math.sqrt(days))));
}

/** Wilder's True Range averaged over the last `days` bars, gaps between days included. */
export function averageTrueRange(bars, days = ATR_DAYS) {
  if (bars.length < 2) return NaN;
  const from = Math.max(1, bars.length - days);
  let total = 0;
  let counted = 0;
  for (let i = from; i < bars.length; i++) {
    const { high, low } = bars[i];
    const previousClose = bars[i - 1].close;
    total += Math.max(high - low, Math.abs(high - previousClose), Math.abs(low - previousClose));
    counted++;
  }
  return counted === 0 ? NaN : total / counted;
}

/** How much this instrument moves, measured from its own bars. */
export function movement(bars) {
  if (bars.length < 2) return { dailySigma: NaN, annualSigma: NaN, atr: NaN, atrFraction: NaN, bars: bars.length, enough: false };
  const returns = [];
  for (let i = 1; i < bars.length; i++) {
    const before = bars[i - 1].close;
    const now = bars[i].close;
    returns.push(before > 0 && now > 0 ? Math.log(now / before) : 0);
  }
  const sigma = standardDeviation(returns);
  const atr = averageTrueRange(bars);
  const last = bars[bars.length - 1].close;
  return {
    dailySigma: sigma,
    annualSigma: sigma * Math.sqrt(TRADING_DAYS),
    atr,
    atrFraction: last > 0 ? atr / last : NaN,
    bars: bars.length,
    enough: bars.length >= MIN_BARS,
  };
}

/**
 * How often a fall that size actually happened, over every window of that length in the record.
 *
 * Each day's low is read rather than its close: a stop is touched intraday, and a day that dipped
 * and recovered is precisely the day a tight stop is taken out on.
 */
export function historicalTouches(bars, dropFraction, days) {
  if (bars.length < days + 1 || dropFraction <= 0) return { touched: 0, windows: 0 };
  let touched = 0;
  let windows = 0;
  for (let start = 0; start + days < bars.length; start++) {
    const from = bars[start].close;
    if (from <= 0) continue;
    const floor = from * (1 - dropFraction);
    let hit = false;
    for (let i = start + 1; i <= start + days && !hit; i++) if (bars[i].low <= floor) hit = true;
    windows++;
    if (hit) touched++;
  }
  return { touched, windows };
}

/** Both answers for one stop, with the words to go with them. */
export function judge(price, stopPrice, bars, days) {
  const dropFraction = price <= 0 ? NaN : (price - stopPrice) / price;
  const move = movement(bars);
  const modelChance = touchChance(dropFraction, move.dailySigma, days);
  const { touched, windows } = historicalTouches(bars, dropFraction, days);
  const historicalChance = windows === 0 ? NaN : touched / windows;
  const atrMultiple = !(move.atr > 0) ? NaN : (price - stopPrice) / move.atr;
  const round = (x) => Math.round(x * 10) / 10;

  let verdict;
  if (Number.isNaN(dropFraction) || dropFraction <= 0) {
    verdict = "The stop is at or above the price, so it would fire straight away.";
  } else {
    const believed = Number.isNaN(historicalChance) ? modelChance : historicalChance;
    if (Number.isNaN(believed)) {
      verdict = "There is not enough price history to say how likely this stop is to be touched.";
    } else {
      const room = Number.isNaN(atrMultiple) ? "" : ` The stop is ${round(atrMultiple)} times this share's average daily range away.`;
      const chance = `On this share's own record, a fall that far happened in ${Math.round(believed * 100)} of every 100 stretches of ${days}${days === 1 ? " day." : " days."}`;
      if (believed >= 0.5) {
        verdict = `${chance} That is more often than not, so this stop is inside the share's ordinary movement: it is likelier to close the position on an average week than on a bad one.${room}`;
      } else if (believed >= 0.2) {
        verdict = `${chance} It will be touched by ordinary movement often enough to plan for.${room}`;
      } else {
        verdict = `${chance} That is outside the share's ordinary movement.${room}`;
      }
    }
  }

  return {
    stopFraction: dropFraction,
    atrMultiple,
    modelChance,
    historicalChance,
    windows,
    touched,
    days,
    verdict,
    insideTheNoise: (Number.isNaN(historicalChance) ? modelChance : historicalChance) >= 0.5,
    tailsMatter: !Number.isNaN(historicalChance) && historicalChance - modelChance >= 0.1,
    movement: move,
  };
}
