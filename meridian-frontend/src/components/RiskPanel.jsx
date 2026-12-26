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

function betaStory(benchmark) {
  if (benchmark?.beta == null) return null;
  const { symbol, beta } = benchmark;
  return `When ${symbol} moved 1%, your portfolio tended to move ${pct(Math.abs(beta))}${beta < 0 ? " the other way" : ""}.`;
}

// Each check in words: what was found, then what the limit is.
const CHECKS = {
  LARGEST_HOLDING: {
    title: "Largest holding",
    text: (c) => `${c.symbol} is ${pct(c.value)} of your portfolio. Over ${c.limit}%, one bad day for it is a bad day for you.`,
  },
  SPREAD: {
    title: "Spread",
    text: (c) =>
      `Your money is spread like ${c.value} equal holdings; ${c.limit} or more is steadier. An index fund counts as one here, though it holds many companies.`,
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
function CheckRow({ check, onSelect }) {
  const words = CHECKS[check.id];
  if (!words) return null; // a check this version of the page doesn't know
  return (
    <li className="flex gap-3 py-3">
      <span
        aria-hidden="true"
        className={`shrink-0 grid place-items-center w-7 h-7 rounded-full ${check.passed ? "bg-panel-2 text-muted" : "bg-accent-dim text-accent"}`}
      >
        <Icon name={check.passed ? "check" : "info"} size={14} strokeWidth={2.2} />
      </span>
      <div className="min-w-0">
        <div className="text-sm font-semibold">
          {words.title}
          <span className={`ml-2 text-xs font-medium ${check.passed ? "text-muted" : "text-accent"}`}>{check.passed ? "Fine" : "Worth a look"}</span>
        </div>
        <p className="text-xs text-muted mt-0.5">{words.text(check)}</p>
        {!check.passed && check.symbol && onSelect && (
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
  const { drawdown, benchmark, checks, spread } = data ?? {};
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
