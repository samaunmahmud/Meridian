// The strategy lab's arithmetic: a port of the backend's service/lab package. Both are held to the worked example that
// tools/strategy_lab_reference.py writes, so neither marks its own homework. The reasons for each step are in the Java.

export const FAMILIES = ["TREND", "MOMENTUM", "REVERSION", "BREAKOUT"];
const BLOCKS = 16;
export const MIN_DAYS = BLOCKS * 30;
export const SHUFFLES = 499;
const LEARNING_SHARE = 0.7;
const SHUFFLE_SEED = 20261226;
const NO_MOVEMENT = 1e-12;
const STILL = 1e-6;

/** Marsaglia's xorshift32, so a market or a shuffle comes out the same here, in Java and in Python. */
export function createDice(seed) {
  let state = Math.imul(seed, 0x9e3779b1) || 0x9e3779b1 | 0;
  const next = () => {
    state ^= state << 13;
    state ^= state >>> 17;
    state ^= state << 5;
    return (state >>> 0) / 4294967296;
  };
  for (let i = 0; i < 8; i++) next();
  return {
    next,
    normal() {
      const radius = Math.sqrt(-2 * Math.log(next()));
      return radius * Math.cos(2 * Math.PI * next());
    },
    shuffle(values) {
      for (let i = values.length - 1; i > 0; i--) {
        const j = Math.floor(next() * (i + 1));
        [values[i], values[j]] = [values[j], values[i]];
      }
    },
  };
}

/** Prices whose every move is independent and averages zero, so there is nothing in them to find. */
export function patternlessMarket(seed, days = 1260, dailyMove = 0.012) {
  const dice = createDice(seed);
  const closes = [100];
  while (closes.length < days) closes.push(closes[closes.length - 1] * (1 + dailyMove * dice.normal()));
  return closes;
}

const SETTINGS = {
  TREND: () => [50, 100, 150, 200].flatMap((slow) => [5, 10, 15, 20, 30, 50].filter((fast) => fast < slow).map((fast) => [fast, slow, 0])),
  MOMENTUM: () => [10, 20, 40, 60, 90, 120, 150, 200].map((back) => [back, 0, 0]),
  REVERSION: () => [10, 20, 40, 60].flatMap((days) => [1, 1.5, 2].map((level) => [days, 0, level])),
  BREAKOUT: () => [10, 20, 40, 60, 100].flatMap((high) => [5, 10, 20].filter((low) => low < high).map((low) => [high, low, 0])),
};

export function grid(families) {
  return FAMILIES.filter((family) => families.includes(family)).flatMap((family) =>
    SETTINGS[family]().map(([first, second, level]) => ({ family, first, second, level })),
  );
}

function warmUpOf({ family, first, second }) {
  if (family === "TREND") return second - 1;
  return family === "REVERSION" ? first - 1 : first;
}
const warmUp = (rules) => rules.reduce((most, rule) => Math.max(most, warmUpOf(rule)), 0);

export const countedDays = (closes, families) => Math.max(0, closes - 1 - warmUp(grid(families)));

/** For each day, 1 when the share is owned from that close to the next. A day's answer never reads a later price. */
export function positions(rule, closes) {
  const { family, first, second, level } = rule;
  const own = new Uint8Array(closes.length);
  if (family === "TREND") {
    let fast = 0;
    let slow = 0;
    for (let t = 0; t < closes.length; t++) {
      fast += closes[t] - (t >= first ? closes[t - first] : 0);
      slow += closes[t] - (t >= second ? closes[t - second] : 0);
      own[t] = t >= second - 1 && fast / first > (slow / second) * (1 + NO_MOVEMENT) ? 1 : 0;
    }
  } else if (family === "MOMENTUM") {
    for (let t = first; t < closes.length; t++) own[t] = closes[t] > closes[t - first] ? 1 : 0;
  } else if (family === "REVERSION") {
    let owning = 0;
    let sum = 0;
    let squares = 0;
    for (let t = 0; t < closes.length; t++) {
      const leaving = t >= first ? closes[t - first] : 0;
      sum += closes[t] - leaving;
      squares += closes[t] * closes[t] - leaving * leaving;
      if (t < first - 1) continue;
      const mean = sum / first;
      const spread = Math.sqrt(Math.max(0, squares / first - mean * mean));
      const away = spread < STILL * mean ? 0 : (closes[t] - mean) / spread;
      if (away <= -level) owning = 1;
      else if (away >= 0) owning = 0;
      own[t] = owning;
    }
  } else {
    const high = extreme(closes, first, 1);
    const low = extreme(closes, second, -1);
    let owning = 0;
    for (let t = first; t < closes.length; t++) {
      if (closes[t] > high[t]) owning = 1;
      else if (closes[t] < low[t]) owning = 0;
      own[t] = owning;
    }
  }
  return own;
}

/** The highest (sign 1) or lowest (sign -1) close of the `days` before each day, the day itself left out. */
function extreme(closes, days, sign) {
  const best = new Float64Array(closes.length);
  const waiting = new Int32Array(closes.length);
  let head = 0;
  let tail = 0;
  for (let t = 1; t < closes.length; t++) {
    while (tail > head && sign * closes[waiting[tail - 1]] <= sign * closes[t - 1]) tail--;
    waiting[tail++] = t - 1;
    if (waiting[head] < t - days) head++;
    best[t] = closes[waiting[head]];
  }
  return best;
}

function returnsOf(closes, own, firstDay, cost) {
  const result = new Float64Array(closes.length - 1 - firstDay);
  let before = 0;
  for (let day = 0; day < result.length; day++) {
    const t = firstDay + day;
    result[day] = (own[t] ? closes[t + 1] / closes[t] - 1 : 0) - (own[t] !== before ? cost : 0);
    before = own[t];
  }
  return result;
}

function sharpeFrom(sum, squares, days, daysPerYear) {
  const variance = (squares - (sum * sum) / days) / (days - 1);
  return variance < NO_MOVEMENT * NO_MOVEMENT ? 0 : (sum / days / Math.sqrt(variance)) * Math.sqrt(daysPerYear);
}

function sharpe(returns, from, to, daysPerYear) {
  let sum = 0;
  let squares = 0;
  for (let i = from; i < to; i++) {
    sum += returns[i];
    squares += returns[i] * returns[i];
  }
  return sharpeFrom(sum, squares, to - from, daysPerYear);
}

function scoreOf(returns, own, firstDay, daysPerYear) {
  let growth = 1;
  let owned = 0;
  let trades = 0;
  let before = 0;
  for (let day = 0; day < returns.length; day++) {
    growth *= 1 + returns[day];
    const now = own[firstDay + day];
    owned += now;
    if (now !== before) trades++;
    before = now;
  }
  return { sharpe: sharpe(returns, 0, returns.length, daysPerYear), growth, exposure: owned / returns.length, trades };
}

/** The first of the highest. */
function highest(values) {
  let best = 0;
  for (let i = 1; i < values.length; i++) if (values[i] > values[best] + NO_MOVEMENT) best = i;
  return best;
}

function runningBest(values) {
  let best = -Infinity;
  return Array.from(values, (value) => (best = Math.max(best, value)));
}

function median(values) {
  const sorted = Float64Array.from(values).sort();
  const middle = sorted.length >> 1;
  return sorted.length % 2 === 1 ? sorted[middle] : (sorted[middle - 1] + sorted[middle]) / 2;
}

function luckOf(closes, rules, observed, firstDay, cost, daysPerYear) {
  const moves = new Float64Array(closes.length - 1);
  for (let i = 0; i < moves.length; i++) moves[i] = closes[i + 1] / closes[i];
  const yours = runningBest(observed);
  const target = yours[yours.length - 1];
  const dice = createDice(SHUFFLE_SEED);
  const runs = [];
  const shuffled = new Float64Array(closes.length);
  for (let round = 0; round < SHUFFLES; round++) {
    dice.shuffle(moves);
    shuffled[0] = closes[0];
    for (let i = 0; i < moves.length; i++) shuffled[i + 1] = shuffled[i] * moves[i];
    runs.push(runningBest(rules.map((rule) => {
      const returns = returnsOf(shuffled, positions(rule, shuffled), firstDay, cost);
      return sharpe(returns, 0, returns.length, daysPerYear);
    })));
  }
  const whole = Float64Array.from(runs, (run) => run[run.length - 1]).sort();
  return {
    pValue: (whole.filter((best) => best >= target - NO_MOVEMENT).length + 1) / (SHUFFLES + 1),
    typicalBest: median(whole),
    unusualBest: whole[Math.ceil(0.95 * SHUFFLES) - 1],
    yours,
    shuffled: rules.map((_, i) => median(runs.map((run) => run[i]))),
  };
}

/** Every way of picking a winner on half the blocks and judging it on the other half. */
export function overfitOf(returns, daysPerYear) {
  const rules = returns.length;
  const length = Math.floor(returns[0].length / BLOCKS);
  const skipped = returns[0].length - length * BLOCKS;
  const sums = returns.map(() => new Float64Array(BLOCKS));
  const squares = returns.map(() => new Float64Array(BLOCKS));
  const wholeSum = new Float64Array(rules);
  const wholeSquares = new Float64Array(rules);
  for (let rule = 0; rule < rules; rule++) {
    for (let block = 0; block < BLOCKS; block++) {
      for (let i = 0; i < length; i++) {
        const r = returns[rule][skipped + block * length + i];
        sums[rule][block] += r;
        squares[rule][block] += r * r;
      }
      wholeSum[rule] += sums[rule][block];
      wholeSquares[rule] += squares[rule][block];
    }
  }

  const half = (length * BLOCKS) / 2;
  const learning = [];
  const after = [];
  let overfitted = 0;
  const inside = new Float64Array(rules);
  const outside = new Float64Array(rules);
  for (let chosen = 0; chosen < 1 << BLOCKS; chosen++) {
    const blocks = [];
    for (let block = 0; block < BLOCKS; block++) if ((chosen >> block) & 1) blocks.push(block);
    if (blocks.length !== BLOCKS / 2) continue;
    for (let rule = 0; rule < rules; rule++) {
      let sum = 0;
      let square = 0;
      for (const block of blocks) {
        sum += sums[rule][block];
        square += squares[rule][block];
      }
      inside[rule] = sharpeFrom(sum, square, half, daysPerYear);
      outside[rule] = sharpeFrom(wholeSum[rule] - sum, wholeSquares[rule] - square, half, daysPerYear);
    }
    const winner = highest(inside);
    if (rankOf(outside, winner) <= (rules + 1) / 2) overfitted++;
    learning.push(inside[winner]);
    after.push(outside[winner]);
  }
  return {
    probability: overfitted / after.length,
    lossShare: after.filter((value) => value < 0).length / after.length,
    medianLearning: median(learning),
    medianAfter: median(after),
    splits: after.length,
  };
}

/** 1 for the worst; rules that tie share the middle of the places they take up. */
function rankOf(values, which) {
  let below = 0;
  let level = 0;
  for (const value of values) {
    if (Math.abs(value - values[which]) <= NO_MOVEMENT) level++;
    else if (value < values[which]) below++;
  }
  return below + (level + 1) / 2;
}

const growthOf = (returns) => {
  const value = [1];
  for (const r of returns) value.push(value[value.length - 1] * (1 + r));
  return value;
};

/** Tries every setting of the chosen ideas on these closes (oldest first) and asks whether the best was luck. */
export function runLab(closes, families, cost, daysPerYear) {
  const rules = grid(families);
  const firstDay = warmUp(rules);
  const days = closes.length - 1 - firstDay;
  if (rules.length === 0 || days < MIN_DAYS) throw new RangeError("Too few days to judge a search on");

  const owned = rules.map((rule) => positions(rule, closes));
  const returns = owned.map((own) => returnsOf(closes, own, firstDay, cost));
  const scores = returns.map((r, i) => scoreOf(r, owned[i], firstDay, daysPerYear));
  const always = new Uint8Array(closes.length).fill(1);
  const holding = returnsOf(closes, always, firstDay, cost);
  const sharpes = scores.map((s) => s.sharpe);

  const splitAt = Math.floor(days * LEARNING_SHARE);
  const learned = returns.map((r) => sharpe(r, 0, splitAt, daysPerYear));
  const winner = highest(learned);

  return {
    firstDay,
    days,
    rules,
    scores,
    best: highest(sharpes),
    hold: scoreOf(holding, always, firstDay, daysPerYear),
    luck: luckOf(closes, rules, sharpes, firstDay, cost, daysPerYear),
    overfit: overfitOf(returns, daysPerYear),
    holdOut: {
      winner,
      splitAt,
      learning: learned[winner],
      after: sharpe(returns[winner], splitAt, days, daysPerYear),
      holdAfter: sharpe(holding, splitAt, days, daysPerYear),
      growth: growthOf(returns[winner]),
      holdGrowth: growthOf(holding),
    },
  };
}

const PASS_MARK = 0.05;
const MAX_CLOSES = 2520;
const CURVE_POINTS = 240;
const DAY = 24 * 60 * 60 * 1000;
const two = (n) => Math.round((n + Math.sign(n) * Number.EPSILON) * 100) / 100;
const percent = (fraction) => two(fraction * 100);

/** The server's answer to POST /lab/search, for prices already found. `dates` is null for a made-up market. */
export function labAnswer({ dates, closes, families, costBps = 25, searches = 1 }) {
  const extra = Math.max(0, closes.length - MAX_CLOSES);
  const used = closes.slice(extra);
  const when = dates?.slice(extra) ?? null;
  const date = (i) => when?.[i] ?? null;

  const jumps = [];
  let gaps = 0;
  for (let i = 1; when && i < used.length; i++) {
    const ratio = used[i] / used[i - 1];
    if (ratio < 0.55 || ratio > 1.9) jumps.push({ date: when[i], changePercent: percent(ratio - 1) });
    if (Date.parse(when[i]) - Date.parse(when[i - 1]) > 7 * DAY) gaps++;
  }

  const days = countedDays(used.length, families);
  const common = { days, daysNeeded: MIN_DAYS, to: date(used.length - 1), tries: grid(families).length, costBps, warnings: { jumps, gaps } };
  if (days < MIN_DAYS) {
    return { verdict: "NOT_ENOUGH", from: date(0), ...common, best: null, hold: null, luck: null, overfit: null, holdOut: null };
  }

  const weekends = when?.some((day) => [0, 6].includes(new Date(day).getUTCDay()));
  const { firstDay, rules, scores, best, hold, luck, overfit, holdOut } = runLab(used, families, costBps / 10000, weekends ? 365 : 252);
  const bar = Math.floor((PASS_MARK / searches) * 10000 + 1e-9) / 10000;
  const last = holdOut.growth.length - 1;
  const step = Math.max(1, Math.ceil(last / CURVE_POINTS));
  const curve = [];
  for (let day = 0; day <= last; day++) {
    if (day % step === 0 || day === last || day === holdOut.splitAt) {
      curve.push({ day, date: date(firstDay + day), rule: percent(holdOut.growth[day] - 1), hold: percent(holdOut.holdGrowth[day] - 1) });
    }
  }
  const pValue = Math.round(luck.pValue * 1000) / 1000;
  return {
    verdict: pValue <= bar ? "PATTERN" : "LUCK",
    from: date(firstDay),
    ...common,
    best: { rule: rules[best], sharpe: two(scores[best].sharpe), returnPercent: percent(scores[best].growth - 1), exposurePercent: percent(scores[best].exposure), trades: scores[best].trades },
    hold: { sharpe: two(hold.sharpe), returnPercent: percent(hold.growth - 1) },
    luck: {
      pValue,
      bar,
      searches,
      shuffles: SHUFFLES,
      typicalBest: two(luck.typicalBest),
      unusualBest: two(luck.unusualBest),
      curve: luck.yours.map((yours, i) => ({ tries: i + 1, yours: two(yours), shuffled: two(luck.shuffled[i]) })),
    },
    overfit: {
      probabilityPercent: percent(overfit.probability),
      lossPercent: percent(overfit.lossShare),
      medianLearning: two(overfit.medianLearning),
      medianAfter: two(overfit.medianAfter),
      splits: overfit.splits,
    },
    holdOut: {
      rule: rules[holdOut.winner],
      splitDate: date(firstDay + holdOut.splitAt),
      splitDay: holdOut.splitAt,
      learning: two(holdOut.learning),
      after: two(holdOut.after),
      holdAfter: two(holdOut.holdAfter),
      curve,
    },
  };
}
