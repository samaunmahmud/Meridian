// Whether the holdings are as spread out as their number makes them look.
//
// A port of the backend's Diversification, kept honest by the same worked example:
// meridian-backend/src/test/resources/diversification-example.json, which the test here reads.
// The figures in that file came from numpy, so neither side is marking its own homework.
//
// Counting holdings, even by weight, answers the wrong question. Five positions split evenly look
// like five bets; if all five fall together, it is closer to one. This reads how they actually
// moved. Choueifaty and Coignard, "Toward Maximum Diversification" (JPM 35:1, 2008), for the ratio.

/** Fewer daily returns than this say nothing dependable about a correlation. */
export const MIN_RETURNS = 20;
export const TRADING_DAYS = 252;

const round = (value, places) => Number(value.toFixed(places));

/** Day-on-day simple returns from closes, oldest first. */
export function dailyReturns(closes) {
  if (!closes || closes.length < 2) return [];
  const out = [];
  for (let i = 1; i < closes.length; i++) {
    if (closes[i - 1] > 0) out.push(closes[i] / closes[i - 1] - 1);
  }
  return out;
}

const mean = (values) => values.reduce((sum, value) => sum + value, 0) / values.length;

/** The sample covariance, dividing by n−1, as every statistics package does. */
export function covariance(a, b) {
  if (a.length < 2) return 0;
  const meanA = mean(a);
  const meanB = mean(b);
  let sum = 0;
  for (let i = 0; i < a.length; i++) sum += (a[i] - meanA) * (b[i] - meanB);
  return sum / (a.length - 1);
}

export const standardDeviation = (values) => Math.sqrt(covariance(values, values));

/** Pearson's correlation. Something that never moves is uncorrelated, not undefined. */
export const correlationOf = (cov, volA, volB) =>
  volA * volB <= 0 ? 0 : Math.max(-1, Math.min(1, cov / (volA * volB)));

/**
 * @param {{symbol: string, weight: number, closes: number[]}[]} holdings
 * @returns the spread, or null when fewer than two holdings have enough history
 */
export function diversification(holdings) {
  const skipped = [];
  const symbols = [];
  let runs = [];
  const rawWeights = [];

  for (const holding of holdings) {
    const daily = dailyReturns(holding.closes);
    if (daily.length < MIN_RETURNS || holding.weight <= 0) {
      skipped.push(holding.symbol);
      continue;
    }
    symbols.push(holding.symbol);
    runs.push(daily);
    rawWeights.push(holding.weight);
  }
  if (symbols.length < 2) return null;

  // The runs must line up day for day, so every one is cut to the shortest.
  const days = Math.min(...runs.map((run) => run.length));
  runs = runs.map((run) => run.slice(run.length - days));
  const total = rawWeights.reduce((sum, weight) => sum + weight, 0);
  const weights = rawWeights.map((weight) => weight / total);

  const vols = runs.map((run) => standardDeviation(run));

  let variance = 0;
  let weightedCorrelation = 0;
  let correlationWeight = 0;
  let closest = null;
  for (let i = 0; i < symbols.length; i++) {
    for (let j = 0; j < symbols.length; j++) {
      const cov = covariance(runs[i], runs[j]);
      variance += weights[i] * weights[j] * cov;
      if (i >= j) continue;
      const correlation = correlationOf(cov, vols[i], vols[j]);
      const pairWeight = weights[i] * weights[j];
      weightedCorrelation += correlation * pairWeight;
      correlationWeight += pairWeight;
      if (closest === null || correlation > closest.correlation) {
        closest = { a: symbols[i], b: symbols[j], correlation: round(correlation, 2) };
      }
    }
  }

  const portfolioVol = Math.sqrt(Math.max(0, variance));
  const averageVol = weights.reduce((sum, weight, i) => sum + weight * vols[i], 0);
  const meanCorrelation = correlationWeight <= 0 ? 0 : weightedCorrelation / correlationWeight;

  // Three cases. Nothing moved: no benefit to measure, ratio 1. The holdings moved but cancel out:
  // the division is by nothing and the ratio runs away, which is a hedge rather than a spread and
  // is called one. Anything in between: the ratio as defined. You cannot hold more independent
  // things than you hold, so the count stops there.
  const nothingMoved = averageVol <= 0;
  const cancelsOut = !nothingMoved && portfolioVol <= averageVol / Math.sqrt(symbols.length);
  const rawRatio = portfolioVol <= 0 ? Infinity : averageVol / portfolioVol;
  const ratio = nothingMoved ? 1 : Math.min(rawRatio, Math.sqrt(symbols.length));
  const hedged = cancelsOut;
  const bets = nothingMoved ? 1 : Math.min(rawRatio * rawRatio, symbols.length);

  return {
    ratio: round(ratio, 2),
    independentBets: round(bets, 1),
    holdingsCounted: symbols.length,
    portfolioVolatility: round(portfolioVol * Math.sqrt(TRADING_DAYS) * 100, 2),
    averageVolatility: round(averageVol * Math.sqrt(TRADING_DAYS) * 100, 2),
    averageCorrelation: round(meanCorrelation, 2),
    closestPair: closest,
    skipped,
    summary: summarise(bets, symbols.length, meanCorrelation, closest, skipped, hedged),
  };
}

function summarise(bets, counted, meanCorrelation, closest, skipped, hedged) {
  const spread = hedged
    ? `These ${counted} holdings move against each other, so they largely cancel out. That is a hedge rather than a spread: it steadies the total, but there is little left to grow.`
    : bets >= counted * 0.8
      ? `These ${counted} holdings pull in different enough directions to be worth holding separately.`
      : `These ${counted} holdings behave like about ${round(bets, 1)} independent ones: they move together more than their number suggests.`;
  const together = closest
    ? ` ${closest.a} and ${closest.b} move together most (correlation ${closest.correlation.toFixed(2)}); the average pair is ${round(meanCorrelation, 2).toFixed(2)}.`
    : "";
  const missing = skipped.length ? ` Left out for want of price history: ${skipped.join(", ")}.` : "";
  return spread + together + missing;
}
