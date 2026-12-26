// What the money earned, as opposed to how the investments did. A port of
// backend service/performance/Returns.java; both test suites read the same fixture so the two
// cannot drift apart. See that file for why the gap between the two returns is not a score
// for anybody's timing.

const DAYS_IN_YEAR = 365;
const LOWEST_RATE = -0.999999;
const HIGHEST_RATE = 100;
const BISECTIONS = 200;
const DAY_MS = 86400000;

/** Whole days between two ISO dates (YYYY-MM-DD), which is what XIRR counts. */
function daysBetween(from, to) {
  return Math.round((Date.parse(`${to}T00:00:00Z`) - Date.parse(`${from}T00:00:00Z`)) / DAY_MS);
}

function presentValue(terms, rate) {
  let total = 0;
  for (const [amount, days] of terms) total += amount / (1 + rate) ** (days / DAYS_IN_YEAR);
  return total;
}

/** Bisection on a bracketed sign change. NaN when the range holds no root; never a guess. */
function solve(terms) {
  let low = LOWEST_RATE;
  let high = HIGHEST_RATE;
  let atLow = presentValue(terms, low);
  const atHigh = presentValue(terms, high);
  if (!Number.isFinite(atLow) || !Number.isFinite(atHigh) || Math.sign(atLow) === Math.sign(atHigh)) return NaN;
  for (let i = 0; i < BISECTIONS; i++) {
    const middle = (low + high) / 2;
    const atMiddle = presentValue(terms, middle);
    if (atMiddle === 0) return middle;
    if (Math.sign(atMiddle) === Math.sign(atLow)) {
      low = middle;
      atLow = atMiddle;
    } else {
      high = middle;
    }
  }
  return (low + high) / 2;
}

function signChanges(terms) {
  let changes = 0;
  let previous = 0;
  for (const [amount] of terms) {
    if (amount === 0) continue;
    if (previous !== 0 && Math.sign(amount) !== Math.sign(previous)) changes++;
    previous = amount;
  }
  return changes;
}

/**
 * The annualised rate the money compounded at (XIRR).
 *
 * `flows` are `{ on: "YYYY-MM-DD", amount }` with paying in positive, taking out negative.
 */
export function moneyWeighted(flows, endValue, endOn) {
  const within = flows.filter((f) => f.on <= endOn).sort((a, b) => a.on.localeCompare(b.on));
  const paidIn = within.filter((f) => f.amount > 0).reduce((sum, f) => sum + f.amount, 0);
  const takenOut = -within.filter((f) => f.amount < 0).reduce((sum, f) => sum + f.amount, 0);
  const profit = takenOut + endValue - paidIn;
  if (within.length === 0 || within[0].on === endOn) {
    return { rate: NaN, unique: true, paidIn, takenOut, endValue, profit, available: false };
  }
  const start = within[0].on;
  const terms = within.map((f) => [-f.amount, daysBetween(start, f.on)]);
  terms.push([endValue, daysBetween(start, endOn)]);
  const rate = solve(terms);
  return { rate, unique: signChanges(terms) <= 1, paidIn, takenOut, endValue, profit, available: !Number.isNaN(rate) };
}

/**
 * The same cash flows, on the same days, put into the benchmark instead. This is the comparison
 * that means something: identical contributions on both sides, so their timing cancels out.
 *
 * `priceOn(day)` gives the price to buy at on or before that day, or NaN.
 */
export function matched(flows, priceOn, endOn) {
  const within = flows.filter((f) => f.on <= endOn).sort((a, b) => a.on.localeCompare(b.on));
  let units = 0;
  let missed = 0;
  const actioned = [];
  for (const flow of within) {
    const price = priceOn(flow.on);
    if (!Number.isFinite(price) || price <= 0) {
      missed++;
      continue;
    }
    const wanted = flow.amount / price;
    if (wanted < 0 && -wanted > units) {
      // Sell down to nothing rather than short the index: nobody could have done that.
      actioned.push({ on: flow.on, amount: -units * price });
      units = 0;
    } else {
      actioned.push(flow);
      units += wanted;
    }
  }
  const finalPrice = priceOn(endOn);
  const endValue = Number.isFinite(finalPrice) ? units * finalPrice : NaN;
  return { units, endValue, rate: moneyWeighted(actioned, endValue, endOn), missed };
}

/** The linear approximation several brokerages report, sometimes mislabelled as time-weighted. */
export function modifiedDietz(startValue, endValue, flows, startOn, endOn) {
  const length = daysBetween(startOn, endOn);
  if (length <= 0) return NaN;
  let net = 0;
  let weighted = 0;
  for (const flow of flows) {
    if (flow.on < startOn || flow.on > endOn) continue;
    const held = (length - daysBetween(startOn, flow.on)) / length;
    net += flow.amount;
    weighted += flow.amount * held;
  }
  const average = startValue + weighted;
  if (average === 0) return NaN;
  return (endValue - startValue - net) / average;
}
