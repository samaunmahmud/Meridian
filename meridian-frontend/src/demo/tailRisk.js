// What the worst 2.5% of days cost, worked out the same way the backend works it out (see TailRisk.java), so the
// browser demo shows the same figures as the real thing rather than a sketch of them.
//
// Returns are fractions (0.01 is 1%) and losses are negative, the convention the published formulas use; every figure
// returned for a loss is a positive number, so 0.02 means "down 2%". Null means it cannot be worked out, never zero.
//
// Sources: Expected Shortfall and Z2 are equations 9 and 6 of C. Acerbi and B. Szekely, "Back-testing expected
// shortfall", Risk, December 2014; the breach-count test is P. Kupiec (1995) and the clustering test is
// P. Christoffersen (1998). The 2.5% tail is the level the Basel market-risk rules measure shortfall over.

/** The tail the Basel market-risk framework measures Expected Shortfall over. */
export const BASEL_TAIL = 0.025;
/** Chi-squared, one degree of freedom, 5%. */
export const CHI2_1DOF_5PCT = 3.841458820694124;
/** Acerbi and Szekely's published 5% level for Z2 (Risk, December 2014, table D). */
export const Z2_REJECT_5PCT = -0.7;

/** The `p` quantile of a sorted sample, by linear interpolation between the two neighbouring days. */
export function quantile(sorted, p) {
  if (sorted.length === 0) throw new Error("no returns");
  if (sorted.length === 1) return sorted[0];
  const position = p * (sorted.length - 1);
  const below = Math.floor(position);
  const above = Math.min(below + 1, sorted.length - 1);
  return sorted[below] + (position - below) * (sorted[above] - sorted[below]);
}

/** VaR and Expected Shortfall from the days that actually happened, or null when there is no tail to average. */
export function historical(daily, tail = BASEL_TAIL) {
  if (daily.length < 2) return null;
  const worst = Math.floor(daily.length * tail);
  if (worst < 1) return null;
  const sorted = [...daily].sort((a, b) => a - b);
  let sum = 0;
  for (let i = 0; i < worst; i++) sum += sorted[i];
  return { valueAtRisk: -quantile(sorted, tail), expectedShortfall: -sum / worst };
}

/** The same two figures if the days followed a bell curve with the same average and spread. */
export function gaussian(daily, tail = BASEL_TAIL) {
  if (daily.length < 2) return null;
  const mean = daily.reduce((a, b) => a + b, 0) / daily.length;
  const sd = Math.sqrt(daily.reduce((a, r) => a + (r - mean) ** 2, 0) / (daily.length - 1));
  if (sd <= 0) return null;
  const z = inverseNormalCdf(tail);
  const density = Math.exp(-0.5 * z * z) / Math.sqrt(2 * Math.PI);
  return { valueAtRisk: -(mean + sd * z), expectedShortfall: -(mean - (sd * density) / tail) };
}

/** Square root of time: the Basel convention for turning one day into several, not a law of markets. */
export function scaleOverDays(oneDay, days) {
  if (days < 1) throw new Error("days must be at least 1");
  return oneDay * Math.sqrt(days);
}

/** Kupiec's proportion-of-failures statistic (1995). Chi-squared, one degree of freedom. */
export function kupiecLr(days, breaches, tail = BASEL_TAIL) {
  if (days < 1) throw new Error("no days");
  if (breaches < 0 || breaches > days) throw new Error("impossible breach count");
  if (breaches === 0) return -2 * days * Math.log(1 - tail);
  if (breaches === days) return -2 * days * Math.log(tail);
  const observed = breaches / days;
  return (
    -2 *
    ((days - breaches) * Math.log(1 - tail) +
      breaches * Math.log(tail) -
      (days - breaches) * Math.log(1 - observed) -
      breaches * Math.log(observed))
  );
}

/** Christoffersen's independence statistic (1998): whether a breach made the next day likelier to breach too. */
export function independenceLr(flags) {
  let n00 = 0;
  let n01 = 0;
  let n10 = 0;
  let n11 = 0;
  for (let i = 1; i < flags.length; i++) {
    if (!flags[i - 1] && !flags[i]) n00 += 1;
    else if (!flags[i - 1] && flags[i]) n01 += 1;
    else if (flags[i - 1] && !flags[i]) n10 += 1;
    else n11 += 1;
  }
  const pairs = n00 + n01 + n10 + n11;
  if (pairs === 0 || n01 + n11 === 0) return 0;
  const logLikelihood = (p, zeros, ones) => (p <= 0 || p >= 1 ? 0 : zeros * Math.log(1 - p) + ones * Math.log(p));
  const pooled = (n01 + n11) / pairs;
  const afterCalm = n00 + n01 === 0 ? 0 : n01 / (n00 + n01);
  const afterBreach = n10 + n11 === 0 ? 0 : n11 / (n10 + n11);
  return (
    -2 *
    (logLikelihood(pooled, n00 + n10, n01 + n11) -
      (logLikelihood(afterCalm, n00, n01) + logLikelihood(afterBreach, n10, n11)))
  );
}

/** Walk the days forward, forecasting each from the `window` before it, then see what that day did. */
export function backtest(daily, tail = BASEL_TAIL, window = 250) {
  if (window < 2 || Math.floor(window * tail) < 1) return null;
  const days = daily.length - window;
  if (days < 1) return null;
  const flags = [];
  let breaches = 0;
  let z2Sum = 0;
  for (let t = 0; t < days; t += 1) {
    const forecast = historical(daily.slice(t, t + window), tail);
    if (!forecast) return null;
    const actual = daily[t + window];
    const breached = actual + forecast.valueAtRisk < 0;
    flags.push(breached ? 1 : 0);
    if (breached) {
      breaches += 1;
      z2Sum += actual / (days * tail * forecast.expectedShortfall);
    }
  }
  const kupiec = kupiecLr(days, breaches, tail);
  const clustering = independenceLr(flags);
  const z2 = breaches === 0 ? null : z2Sum + 1;
  return {
    days,
    breaches,
    expectedBreaches: days * tail,
    windowDays: window,
    countStatistic: kupiec,
    countOk: kupiec <= CHI2_1DOF_5PCT,
    clusterStatistic: clustering,
    clusterOk: clustering <= CHI2_1DOF_5PCT,
    shortfallZ: z2,
    shortfallOk: z2 === null || z2 >= Z2_REJECT_5PCT,
  };
}

/** The standard normal distribution function. */
export function normalCdf(x) {
  return 0.5 * erfc(-x / Math.SQRT2);
}

/** Its inverse, by Peter Acklam's rational approximation with one Halley step. */
export function inverseNormalCdf(p) {
  if (p <= 0 || p >= 1) throw new Error("p must be between 0 and 1, exclusive");
  const a = [-3.969683028665376e1, 2.209460984245205e2, -2.759285104469687e2, 1.38357751867269e2, -3.066479806614716e1, 2.506628277459239];
  const b = [-5.447609879822406e1, 1.615858368580409e2, -1.556989798598866e2, 6.680131188771972e1, -1.328068155288572e1];
  const c = [-7.784894002430293e-3, -3.223964580411365e-1, -2.400758277161838, -2.549732539343734, 4.374664141464968, 2.938163982698783];
  const d = [7.784695709041462e-3, 3.224671290700398e-1, 2.445134137142996, 3.754408661907416];
  const low = 0.02425;
  let x;
  if (p < low) {
    const q = Math.sqrt(-2 * Math.log(p));
    x = (((((c[0] * q + c[1]) * q + c[2]) * q + c[3]) * q + c[4]) * q + c[5]) / ((((d[0] * q + d[1]) * q + d[2]) * q + d[3]) * q + 1);
  } else if (p <= 1 - low) {
    const q = p - 0.5;
    const r = q * q;
    x =
      ((((((a[0] * r + a[1]) * r + a[2]) * r + a[3]) * r + a[4]) * r + a[5]) * q) /
      (((((b[0] * r + b[1]) * r + b[2]) * r + b[3]) * r + b[4]) * r + 1);
  } else {
    const q = Math.sqrt(-2 * Math.log(1 - p));
    x = -(((((c[0] * q + c[1]) * q + c[2]) * q + c[3]) * q + c[4]) * q + c[5]) / ((((d[0] * q + d[1]) * q + d[2]) * q + d[3]) * q + 1);
  }
  const u = (normalCdf(x) - p) / (Math.exp(-0.5 * x * x) / Math.sqrt(2 * Math.PI));
  return x - u / (1 + (x * u) / 2);
}

// The complementary error function, W. J. Cody's rational Chebyshev approximation as used in Numerical Recipes.
function erfc(x) {
  const z = Math.abs(x);
  const t = 2 / (2 + z);
  const ty = 4 * t - 2;
  const cof = [
    -1.3026537197817094, 6.4196979235649026e-1, 1.9476473204185836e-2, -9.561514786808631e-3, -9.46595344482036e-4,
    3.66839497852761e-4, 4.2523324806907e-5, -2.0278578112534e-5, -1.624290004647e-6, 1.30365583558e-6,
    1.5626441722e-8, -8.5238095915e-8, 6.529054439e-9, 5.059343495e-9, -9.91364156e-10, -2.27365122e-10,
    9.6467911e-11, 2.394038e-12, -6.886027e-12, 8.94487e-13, 3.13092e-13, -1.12708e-13, 3.81e-16, 7.106e-15,
  ];
  let d = 0;
  let dd = 0;
  for (let j = cof.length - 1; j > 0; j -= 1) {
    const tmp = d;
    d = ty * d - dd + cof[j];
    dd = tmp;
  }
  const answer = t * Math.exp(-z * z + 0.5 * (cof[0] + ty * d) - dd);
  return x >= 0 ? answer : 2 - answer;
}
