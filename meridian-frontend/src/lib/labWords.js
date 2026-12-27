// The strategy lab's figures in words. The server sends codes and numbers, so the sentences live in one place.

export const IDEAS = [
  { key: "TREND", name: "Follow the trend", what: "Own it while its short average is above its long one" },
  { key: "MOMENTUM", name: "Momentum", what: "Own it while it is higher than some days ago" },
  { key: "REVERSION", name: "Buy the dip", what: "Buy when it falls far below its average, sell when it recovers" },
  { key: "BREAKOUT", name: "Breakout", what: "Buy on a new high, sell on a new low" },
];

const plain = (value) => value.toFixed(2).replace("-", "−");

export function ruleInWords({ family, first, second, level }) {
  switch (family) {
    case "TREND":
      return `Own it while its ${first}-day average is above its ${second}-day average`;
    case "MOMENTUM":
      return `Own it while it is higher than ${first} days ago`;
    case "REVERSION":
      return `Buy when it falls ${Number(level)} standard ${Number(level) === 1 ? "deviation" : "deviations"} below its ${first}-day average, sell when it is back there`;
    default:
      return `Buy on a ${first}-day high, sell on a ${second}-day low`;
  }
}

/** A p-value as something a person can picture. It is never rounded to certainty in either direction. */
export function timesInAHundred(p) {
  const times = Math.round(p * 100);
  if (times < 1) return "fewer than 1 time in 100";
  if (times === 100 && p < 1) return "more than 99 times in 100";
  return `${times} ${times === 1 ? "time" : "times"} in 100`;
}

/** The heading and the sentence under it. `patternless` is true when the market was made up with nothing in it. */
export function verdictInWords(result, patternless) {
  const often = timesInAHundred(result.luck.pValue);
  const shuffle = `Put the same days in a random order and the same search does at least as well ${often}.`;
  if (result.verdict === "PATTERN") {
    return patternless
      ? { title: "A false alarm", text: `${shuffle} That passes the test, and yet this market was made with no pattern in it. About 1 made-up market in 20 will do this, which is what a 5% test means.` }
      : { title: "More than luck, on these prices", text: `${shuffle} So the order the days came in mattered. That is a fact about the past, and not a promise about what comes next.` };
  }
  return {
    title: "Luck would do this",
    text: `${shuffle} ${patternless ? "This market was made with no pattern in it, so luck is all there was to find." : "There is no good reason to think the winning rule found anything."}`,
  };
}

/** What the overfitting figures add up to, including the case that is easy to misread. */
export function overfitInWords({ probabilityPercent, lossPercent, medianLearning, medianAfter }) {
  const fell = `Picked on one half of the days, the winner had a typical Sharpe ratio of ${plain(medianLearning)}. On the other half it had ${plain(medianAfter)}.`;
  if (probabilityPercent >= 40 && lossPercent <= 10) {
    return `${fell} The winner often finished in the lower half, but it rarely lost money: many of these settings did about equally well, so which one came first says little.`;
  }
  if (probabilityPercent >= 40) return `${fell} Being the best in the past was no better than picking a rule out of a hat.`;
  return `${fell} The past winner tended to stay in the better half.`;
}
