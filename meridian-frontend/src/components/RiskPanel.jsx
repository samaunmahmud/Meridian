import { useEffect, useState } from "react";
import { Area, AreaChart, ReferenceLine, ResponsiveContainer, Tooltip, YAxis } from "recharts";
import { getRisk } from "../lib/api";
import Icon from "./Icon";
import Segmented from "./Segmented";
import Skeleton from "./Skeleton";
import Stat from "./Stat";

const RANGES = [
  { key: "3M", label: "3M" },
  { key: "1Y", label: "1Y" },
  { key: "ALL", label: "All" },
];

function number(value) {
  return value == null ? "—" : `${value < 0 ? "−" : ""}${Math.abs(value).toFixed(2)}`;
}

function pct(value) {
  return value == null ? "—" : `${number(value)}%`;
}

function day(at) {
  return new Date(at).toLocaleDateString("en-GB", { day: "numeric", month: "short", year: "numeric" });
}

function fallStory(drawdown) {
  if (!drawdown.troughAt) return "Your portfolio has not been below an earlier high in this window.";
  const fall = `Fell ${pct(Math.abs(drawdown.max))} between ${day(drawdown.peakAt)} and ${day(drawdown.troughAt)}`;
  return drawdown.recoveredAt
    ? `${fall}, and was back at its high by ${day(drawdown.recoveredAt)}.`
    : `${fall}. It is now ${pct(Math.abs(drawdown.current))} below its highest point.`;
}

// The three published tests, in words a person can act on. `ok` true means the history is consistent with the figure.
const TESTS = {
  count: {
    title: "How often it was wrong",
    ok: (b) => `${b.breaches} of ${b.days} days fell further than the figure, against ${b.expectedBreaches} expected. That is within chance.`,
    bad: (b) => `${b.breaches} of ${b.days} days fell further than the figure, against ${b.expectedBreaches} expected. Too far out to be luck, so the figure is the wrong size.`,
  },
  cluster: {
    title: "Whether bad days came together",
    ok: () => "The days it missed were spread out, which is what an honest figure looks like.",
    bad: () => "The days it missed arrived in a run. A figure worked out from calm days is slow to notice a storm.",
  },
  shortfall: {
    title: "How deep the misses were",
    ok: () => "On the days it was wrong, the losses were about as deep as the average above said they would be.",
    bad: () => "On the days it was wrong, the losses were deeper than the average above said they would be.",
  },
};

function TestRow({ id, ok, text }) {
  const words = TESTS[id];
  return (
    <li className="flex gap-3 py-3">
      <span
        aria-hidden="true"
        className={`shrink-0 grid place-items-center w-7 h-7 rounded-full ${ok ? "bg-panel-2 text-muted" : "bg-accent-dim text-accent"}`}
      >
        <Icon name={ok ? "check" : "info"} size={14} strokeWidth={2.2} />
      </span>
      <div className="min-w-0">
        <div className="text-sm font-semibold">
          {words.title}
          <span className={`ml-2 text-xs font-medium ${ok ? "text-muted" : "text-accent"}`}>{ok ? "Holds up" : "Does not hold up"}</span>
        </div>
        <p className="text-xs text-muted mt-0.5">{text}</p>
      </div>
    </li>
  );
}

// What the worst days cost, how the bell curve's answer compares, and whether the history backs the figure up.
function BadDays({ tail }) {
  const { observed, normal, backtest } = tail;
  if (!observed) {
    return (
      <div className="mt-5">
        <h3 className="text-sm font-semibold">On a bad day</h3>
        <p className="text-xs text-muted mt-0.5">
          The worst {tail.tailPercent}% of days need {tail.daysNeeded} days of returns before there is a tail to average; this window has {tail.daysUsed}. One
          bad afternoon is a fact about that afternoon, not about your portfolio.
        </p>
      </div>
    );
  }
  const gap = normal ? observed.expectedShortfall - normal.expectedShortfall : null;
  return (
    <div className="mt-5">
      <h3 className="text-sm font-semibold">On a bad day</h3>
      <p className="text-xs text-muted mt-0.5 mb-3">
        Volatility describes an ordinary day. These two describe the worst {tail.tailPercent}% of them, measured from the {tail.daysUsed} days you actually had.
      </p>
      <dl className="grid grid-cols-2 gap-3">
        <Stat label="Bad day starts at" value={pct(observed.valueAtRisk)} sub={`Worst ${tail.tailPercent}% of days`} />
        <Stat label="Average bad day" value={pct(observed.expectedShortfall)} sub="Once you are in them" />
      </dl>
      <p className="text-xs text-muted mt-3">
        {normal ? (
          <>
            A bell curve fitted to the same days puts the average bad day at {pct(normal.expectedShortfall)}
            {gap > 0.005
              ? `, ${pct(gap)} kinder than what happened. Real markets have fatter tails than the curve, which is why the figure above is the measured one.`
              : `, about the same as what happened. These days were close to a bell curve.`}
          </>
        ) : (
          "Your value never moved over this window, so there is nothing to fit a curve to."
        )}{" "}
        Over ten such days in a row, the average works out at {pct(tail.tenDayShortfall)} by the square-root-of-time rule, which assumes each day is independent
        of the last. A crisis is exactly when that assumption breaks.
      </p>

      <h4 className="text-sm font-semibold mt-5">Does the figure hold up?</h4>
      {backtest ? (
        <>
          <p className="text-xs text-muted mt-0.5">
            Each of the last {backtest.days} days was forecast from the {backtest.windowDays} days before it, and then checked against what that day did. Nothing
            in a forecast had seen the day it was forecasting.
          </p>
          <ul className="divide-y divide-line">
            <TestRow id="count" ok={backtest.countOk} text={TESTS.count[backtest.countOk ? "ok" : "bad"](backtest)} />
            <TestRow id="cluster" ok={backtest.clusterOk} text={TESTS.cluster[backtest.clusterOk ? "ok" : "bad"](backtest)} />
            {backtest.shortfallZ != null && (
              <TestRow id="shortfall" ok={backtest.shortfallOk} text={TESTS.shortfall[backtest.shortfallOk ? "ok" : "bad"](backtest)} />
            )}
          </ul>
        </>
      ) : (
        <p className="text-xs text-muted mt-0.5">
          Testing the figure against days it has not seen needs {tail.backtestDaysNeeded} days of returns: a long window to forecast from, and enough days
          after it to judge the forecast on. This window has {tail.daysUsed}, so the figure above is untested.
        </p>
      )}
    </div>
  );
}

function betaStory(benchmark) {
  if (benchmark?.beta == null) return null;
  const { symbol, beta } = benchmark;
  return `When ${symbol} moved 1%, your portfolio tended to move ${pct(Math.abs(beta))}${beta < 0 ? " the other way" : ""}.`;
}

// Each check in words: what was found, then what the limit is.
const CHECKS = {
  LARGEST_HOLDING: {
    title: "Largest company",
    // "At least", because a fund whose contents are not loaded could hold more of the same company.
    text: (c) =>
      `${c.symbol} is at least ${pct(c.value)} of your money, counting what you hold through funds. `
      + `Over ${c.limit}%, one bad day for it is a bad day for you.`,
  },
  SPREAD: {
    title: "Spread",
    text: (c) =>
      `Your money behaves like ${c.value} separate companies, once the funds you hold are opened up; `
      + `${c.limit} or more is steadier.`,
  },
  CRYPTO: {
    title: "Crypto",
    text: (c) => `${pct(c.value)} of your portfolio is crypto, which swings harder than stocks. The mark here is ${c.limit}%.`,
  },
  FEES: {
    title: "Commission",
    text: (c) => `Commission has used up ${pct(c.value)} of the money you put in. Over ${c.limit}%, trading less often helps.`,
  },
};

// Green and red are kept for gains and losses, so a check uses the accent colour to stand out.
// A check can also come back unanswerable, when the contents of a fund held are not loaded. That is
// shown as its own thing: calling it a pass would be the comforting lie and a failure the alarming
// one, and both claim to know something nobody here knows.
const VERDICTS = {
  PASSED: { label: "Fine", icon: "check", tone: "bg-panel-2 text-muted", word: "text-muted" },
  FAILED: { label: "Worth a look", icon: "info", tone: "bg-accent-dim text-accent", word: "text-accent" },
  UNKNOWN: { label: "Can't tell yet", icon: "info", tone: "bg-panel-2 text-muted", word: "text-muted" },
};

function CheckRow({ check, onSelect }) {
  const words = CHECKS[check.id];
  if (!words) return null; // a check this version of the page doesn't know
  // Older replies carried a boolean and no verdict; treat those as before.
  const verdict = VERDICTS[check.verdict] ?? (check.passed ? VERDICTS.PASSED : VERDICTS.FAILED);
  const unresolved = check.verdict === "UNKNOWN";
  return (
    <li className="flex gap-3 py-3">
      <span aria-hidden="true" className={`shrink-0 grid place-items-center w-7 h-7 rounded-full ${verdict.tone}`}>
        <Icon name={verdict.icon} size={14} strokeWidth={2.2} />
      </span>
      <div className="min-w-0">
        <div className="text-sm font-semibold">
          {words.title}
          <span className={`ml-2 text-xs font-medium ${verdict.word}`}>{verdict.label}</span>
        </div>
        <p className="text-xs text-muted mt-0.5">{unresolved && check.note ? check.note : words.text(check)}</p>
        {check.verdict === "FAILED" && check.symbol && onSelect && (
          <button type="button" onClick={() => onSelect({ symbol: check.symbol })} className="text-xs font-semibold text-accent mt-1 hover:underline">
            Open {check.symbol}
          </button>
        )}
      </div>
    </li>
  );
}

function ChartTooltip({ active, payload }) {
  if (!active || !payload?.length) return null;
  const point = payload[0].payload;
  return (
    <div className="bg-panel-2 border border-line rounded-xl px-3 py-2 text-xs shadow-xl font-mono">
      <div>{point.value === 0 ? "At its high" : `${pct(Math.abs(point.value))} below its high`}</div>
      <div className="text-dim mt-0.5">{new Date(point.at).toLocaleString()}</div>
    </div>
  );
}

// How bumpy the ride has been (volatility, falls, return for the risk taken) and how today's money is spread.
// `symbol` is the ticker "You vs the market" compares with; beta is measured against the same one.
export default function RiskPanel({ refreshKey, symbol, onSelect }) {
  const [range, setRange] = useState("ALL");
  const [data, setData] = useState(null);
  const [failed, setFailed] = useState(false);

  // A stale answer (an earlier, slower request) is ignored.
  useEffect(() => {
    let live = true;
    getRisk(range, symbol)
      .then((d) => live && (setData(d), setFailed(false)))
      .catch(() => live && setFailed(true));
    return () => {
      live = false;
    };
  }, [range, symbol, refreshKey]);

  if (failed && !data) return null;

  const waiting = data && data.dailyReturns < data.daysNeeded;
  const { drawdown, benchmark, checks, tail, spread } = data ?? {};
  const beta = betaStory(benchmark);

  return (
    <section className="bg-panel rounded-[28px] p-5 sm:p-6" aria-labelledby="risk-heading">
      <div className="flex flex-wrap items-center justify-between gap-3 mb-4">
        <h2 id="risk-heading" className="text-lg font-bold">
          Risk
        </h2>
        <Segmented options={RANGES} value={range} onChange={setRange} label="Risk window" />
      </div>

      {!data ? (
        <Skeleton className="h-48 w-full" />
      ) : (
        <>
          <dl className="grid grid-cols-2 gap-3">
            <Stat label="Volatility" value={pct(data.volatility)} sub={benchmark?.volatility != null ? `${benchmark.symbol} ${pct(benchmark.volatility)}` : "Yearly swing"} />
            <Stat label="Deepest fall" value={pct(drawdown?.max)} valueClass={drawdown?.max < 0 ? "text-loss" : ""} sub="From high to low" />
            <Stat label="Sharpe ratio" value={number(data.sharpe)} sub="Return per risk" />
            <Stat label="Sortino ratio" value={number(data.sortino)} sub="Only falls as risk" />
          </dl>

          {waiting && (
            <p className="text-xs text-muted mt-3">
              Volatility and the ratios need {data.daysNeeded} days of returns; this window has {data.dailyReturns}. A yearly figure from fewer would be mostly
              luck.
            </p>
          )}

          {drawdown && (
            <div className="mt-5">
              <h3 className="text-sm font-semibold">Below its high</h3>
              <p className="text-xs text-muted mt-0.5 mb-2">{fallStory(drawdown)}</p>
              {drawdown.troughAt && (
                <div role="img" aria-label={`Distance below the highest value so far. ${fallStory(drawdown)}`}>
                  <ResponsiveContainer width="100%" height={110}>
                    <AreaChart data={drawdown.points} margin={{ top: 5, right: 0, left: 0, bottom: 0 }}>
                      <YAxis domain={["dataMin", 0]} hide />
                      <ReferenceLine y={0} stroke="var(--c-line)" strokeDasharray="3 3" />
                      <Tooltip content={<ChartTooltip />} />
                      <Area type="linear" dataKey="value" stroke="var(--c-loss)" strokeWidth={2} fill="var(--c-loss)" fillOpacity={0.15} dot={false} isAnimationActive={false} />
                    </AreaChart>
                  </ResponsiveContainer>
                </div>
              )}
            </div>
          )}

          {tail && <BadDays tail={tail} />}

          {beta && <p className="text-sm text-muted mt-4">{beta}</p>}

          {spread && <SpreadPanel spread={spread} />}

          {checks.length > 0 && (
            <>
              <h3 className="text-sm font-semibold mt-5">How your money is spread now</h3>
              <ul className="divide-y divide-line">
                {checks.map((c) => (
                  <CheckRow key={c.id} check={c} onSelect={onSelect} />
                ))}
              </ul>
            </>
          )}

          <p className="text-xs text-dim mt-4">
            Rules of thumb, not advice. Deposits and withdrawals are left out. The ratios are measured against {Number(data.riskFreeRate)}% a year.
          </p>
        </>
      )}
    </section>
  );
}

/**
 * Whether the holdings are as spread out as their number makes them look.
 *
 * The check above counts holdings by weight, which cannot tell five bets from one bet in five
 * sets of clothes. This reads the prices: how each holding actually moved, and how much of that
 * movement they share.
 */
function SpreadPanel({ spread }) {
  const bets = Number(spread.independentBets);
  const counted = spread.holdingsCounted;
  const thin = bets < counted * 0.8;

  return (
    <section className="mt-5" aria-labelledby="spread-really">
      <h3 id="spread-really" className="text-sm font-semibold">
        How spread out they really are
      </h3>

      <div className="flex flex-wrap gap-x-8 gap-y-3 mt-2">
        <Figure label="Holdings" value={counted} />
        <Figure
          label="Independent bets"
          value={bets}
          tone={thin ? "text-loss" : undefined}
          title="How many uncorrelated holdings of equal size would give the same benefit"
        />
        <Figure label="Their own swing" value={`${Number(spread.averageVolatility)}%`} title="Weighted average volatility a year" />
        <Figure label="Together" value={`${Number(spread.portfolioVolatility)}%`} title="The portfolio's volatility a year, from the weights and correlations" />
      </div>

      <p className="text-sm text-muted mt-2">{spread.summary}</p>
    </section>
  );
}

function Figure({ label, value, tone, title }) {
  return (
    <div title={title}>
      <div className="text-xs text-dim">{label}</div>
      <div className={`text-lg font-display font-semibold tabular-nums ${tone ?? ""}`}>{value}</div>
    </div>
  );
}
