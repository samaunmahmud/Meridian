import { useEffect, useRef, useState } from "react";
import { Line, LineChart, ReferenceLine, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import { getTickers, searchLab } from "../lib/api";
import { inDemo } from "../lib/demoMode";
import { IDEAS, overfitInWords, ruleInWords, verdictInWords } from "../lib/labWords";
import { readPriceFile } from "../lib/priceFile";
import Icon from "./Icon";
import { PillSelect } from "./PickerRow";
import Segmented from "./Segmented";
import Skeleton from "./Skeleton";
import Stat from "./Stat";

const SOURCES = [
  { key: "patternless", label: "No pattern" },
  { key: "share", label: "A share" },
  { key: "file", label: "My file" },
];
// The market the page opens on. Over 400 of them the middle best Sharpe ratio was 0.52, and this one has 0.54, so what
// people see first is an ordinary amount of luck and not a hand-picked amount.
const FIRST_MARKET = 19;
// Per buy or sell, in hundredths of a percent. The first is Meridian's own commission.
const COSTS = [
  { bps: 25, label: "0.25% (Meridian's commission)" },
  { bps: 10, label: "0.10%" },
  { bps: 50, label: "0.50%" },
  { bps: 0, label: "Free" },
];

const signed = (value, places = 1) => `${value > 0 ? "+" : value < 0 ? "−" : ""}${Math.abs(value).toFixed(places)}%`;
const plain = (value) => (value < 0 ? `−${Math.abs(value).toFixed(2)}` : value.toFixed(2));
const day = (iso) => new Date(`${iso}T12:00:00Z`).toLocaleDateString("en-GB", { day: "numeric", month: "short", year: "numeric", timeZone: "UTC" });

function Card({ id, title, children }) {
  return (
    <section className="bg-panel rounded-[28px] p-5 sm:p-6 min-w-0" aria-labelledby={id}>
      <h2 id={id} className="text-lg font-bold">{title}</h2>
      {children}
    </section>
  );
}

function Key({ color, children }) {
  return (
    <span className="inline-flex items-center gap-2">
      <span aria-hidden="true" className="inline-block w-4 h-0.5 rounded-full" style={{ background: color }} />
      {children}
    </span>
  );
}

function Tip({ active, payload, title, rows }) {
  if (!active || !payload?.length) return null;
  const point = payload[0].payload;
  return (
    <div className="bg-panel-2 border border-line rounded-xl px-3 py-2 text-xs shadow-xl font-mono">
      <div className="text-dim mb-0.5">{title(point)}</div>
      {rows(point).map(([label, value]) => (
        <div key={label}>
          <span className="text-muted">{label} </span>
          {value}
        </div>
      ))}
    </div>
  );
}

const AXIS = { tick: { fill: "var(--c-dim)", fontSize: 11 }, tickLine: false, axisLine: false };

/** How good "the best so far" looks after each try, on these prices and on the same days shuffled. */
function LuckChart({ luck, tries }) {
  const last = luck.curve[luck.curve.length - 1];
  return (
    <>
      <div className="mt-3 mb-2 flex flex-wrap gap-x-5 gap-y-1 text-xs text-muted">
        <Key color="var(--c-s1)">Best so far, these prices</Key>
        <Key color="var(--c-s2)">Best so far, shuffled days</Key>
      </div>
      <div role="img" aria-label={`Best Sharpe ratio after each of ${tries} tries. These prices end at ${plain(last.yours)}; shuffled days typically reach ${plain(last.shuffled)}, having started at ${plain(luck.curve[0].shuffled)}.`}>
        <ResponsiveContainer width="100%" height={200}>
          <LineChart data={luck.curve} margin={{ top: 5, right: 8, left: 0, bottom: 0 }}>
            <XAxis dataKey="tries" type="number" domain={[1, tries]} tickCount={6} allowDecimals={false} {...AXIS} />
            <YAxis width={40} tickFormatter={plain} {...AXIS} />
            <ReferenceLine y={0} stroke="var(--c-line)" strokeDasharray="3 3" />
            <Tooltip content={<Tip title={(p) => `After ${p.tries} ${p.tries === 1 ? "try" : "tries"}`} rows={(p) => [["These prices", plain(p.yours)], ["Shuffled", plain(p.shuffled)]]} />} />
            <Line type="stepAfter" dataKey="shuffled" stroke="var(--c-s2)" strokeWidth={2} dot={false} isAnimationActive={false} />
            <Line type="stepAfter" dataKey="yours" stroke="var(--c-s1)" strokeWidth={2} dot={false} isAnimationActive={false} />
          </LineChart>
        </ResponsiveContainer>
      </div>
      <p className="mt-1 text-center text-xs text-dim">Rules tried</p>
    </>
  );
}

/** The rule that won the first 70% of the days, through the 30% it was not picked on. */
function HoldOutChart({ holdOut }) {
  const end = holdOut.curve[holdOut.curve.length - 1];
  const when = (point) => (point.date ? day(point.date) : `Day ${point.day}`);
  return (
    <>
      <div className="mt-3 mb-2 flex flex-wrap gap-x-5 gap-y-1 text-xs text-muted">
        <Key color="var(--c-s1)">The rule</Key>
        <Key color="var(--c-s2)">Buying once and holding</Key>
      </div>
      <div role="img" aria-label={`The rule ends at ${signed(end.rule)} and holding at ${signed(end.hold)}. The rule was picked on the days before ${holdOut.splitDate ? day(holdOut.splitDate) : `day ${holdOut.splitDay}`}.`}>
        <ResponsiveContainer width="100%" height={220}>
          <LineChart data={holdOut.curve} margin={{ top: 18, right: 8, left: 0, bottom: 0 }}>
            <XAxis dataKey="day" type="number" domain={[0, end.day]} hide />
            <YAxis width={44} tickFormatter={(v) => `${v}%`} {...AXIS} />
            <ReferenceLine y={0} stroke="var(--c-line)" strokeDasharray="3 3" />
            <ReferenceLine x={holdOut.splitDay} stroke="var(--c-dim)" label={{ value: "Picked here", position: "top", fill: "var(--c-dim)", fontSize: 11 }} />
            <Tooltip content={<Tip title={when} rows={(p) => [["Rule", signed(p.rule)], ["Holding", signed(p.hold)]]} />} />
            <Line type="linear" dataKey="hold" stroke="var(--c-s2)" strokeWidth={2} dot={false} isAnimationActive={false} />
            <Line type="linear" dataKey="rule" stroke="var(--c-s1)" strokeWidth={2} dot={false} isAnimationActive={false} />
          </LineChart>
        </ResponsiveContainer>
      </div>
    </>
  );
}

function Warnings({ warnings }) {
  const [first] = warnings.jumps;
  if (!first && warnings.gaps === 0) return null;
  return (
    <div className="flex gap-2 rounded-2xl bg-loss-dim p-4 text-sm" role="note">
      <Icon name="info" className="mt-0.5" />
      <div className="space-y-1">
        {first && (
          <p>
            The price moved {signed(first.changePercent, 0)} on {day(first.date)}
            {warnings.jumps.length > 1 && `, and there ${warnings.jumps.length === 2 ? "is 1 more day" : `are ${warnings.jumps.length - 1} more days`} like it`}. That is
            usually a share split the prices were not adjusted for, and it makes every figure below wrong. Use adjusted prices.
          </p>
        )}
        {warnings.gaps > 0 && (
          <p>
            {warnings.gaps === 1 ? "There is 1 stretch" : `There are ${warnings.gaps} stretches`} of more than a week with no price. Each is counted as a single day's move.
          </p>
        )}
      </div>
    </div>
  );
}

function Results({ result, patternless }) {
  const { best, hold, luck, overfit, holdOut } = result;
  const verdict = verdictInWords(result, patternless);
  const found = result.verdict === "PATTERN" && !patternless;
  return (
    <div className="space-y-6">
      <Warnings warnings={result.warnings} />

      <section className={`rounded-[28px] p-5 sm:p-6 ${found ? "bg-gain-dim" : "bg-accent-dim"}`} aria-labelledby="lab-verdict">
        <h2 id="lab-verdict" className="text-2xl font-display">{verdict.title}</h2>
        <p className="mt-2 max-w-[70ch] text-[15px] leading-relaxed">{verdict.text}</p>
        {luck.searches > 1 && (
          <p className="mt-2 max-w-[70ch] text-sm leading-relaxed text-muted">
            This is search {luck.searches} of the same prices. Trying again until something passes is the same mistake as trying many rules, so the
            bar is now {(luck.bar * 100).toFixed(luck.bar < 0.01 ? 2 : 1)} in 100 instead of 5.
          </p>
        )}
      </section>

      <Card id="lab-best" title={`The best of ${result.tries} rules`}>
        <p className="mt-1 text-[15px]">{ruleInWords(best.rule)}.</p>
        <dl className="mt-4 grid grid-cols-2 lg:grid-cols-4 gap-3">
          <Stat label="It made" value={signed(best.returnPercent)} sub={`Holding made ${signed(hold.returnPercent)}`} />
          <Stat label="Sharpe ratio" value={plain(best.sharpe)} sub={`Holding had ${plain(hold.sharpe)}`} />
          <Stat label="Time in the market" value={`${best.exposurePercent.toFixed(0)}%`} sub={`${best.trades} buys and sells`} />
          <Stat label="Days tested" value={result.days.toLocaleString("en-GB")} sub={result.from ? `From ${day(result.from)}` : "Made-up prices"} />
        </dl>
        <p className="mt-3 text-xs text-dim">
          On its own, this is the screenshot people share. The winner of {result.tries} tries is flattered by the trying, whatever it found.
        </p>
      </Card>

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-6 items-start">
        <Card id="lab-luck" title="The more you try, the better luck looks">
          <LuckChart luck={luck} tries={result.tries} />
          <p className="mt-3 text-sm leading-relaxed text-muted">
            In {luck.shuffles} shuffles of these days, the best rule typically reached a Sharpe ratio of {plain(luck.typicalBest)}, and 1 in 20 passed{" "}
            {plain(luck.unusualBest)}. Yours reached {plain(best.sharpe)}.
          </p>
        </Card>

        <Card id="lab-holdout" title="Pick it early, then live with it">
          <HoldOutChart holdOut={holdOut} />
          <p className="mt-3 text-sm leading-relaxed text-muted">
            The winner of the first 70% of the days: {ruleInWords(holdOut.rule).replace(/^./, (c) => c.toLowerCase())}. Its Sharpe ratio was{" "}
            {plain(holdOut.learning)} while it was being picked and {plain(holdOut.after)} afterwards. Holding had {plain(holdOut.holdAfter)} over those later days.
          </p>
        </Card>
      </div>

      <Card id="lab-overfit" title="Does the past winner keep winning?">
        <dl className="mt-4 grid grid-cols-1 sm:grid-cols-2 gap-3">
          <Stat label="Finished in the lower half" value={`${overfit.probabilityPercent.toFixed(0)}%`} sub="50% is what a coin would do" />
          <Stat label="Lost money afterwards" value={`${overfit.lossPercent.toFixed(0)}%`} sub={`Over ${overfit.splits.toLocaleString("en-GB")} ways to split the days`} />
        </dl>
        <p className="mt-3 max-w-[75ch] text-sm leading-relaxed text-muted">{overfitInWords(overfit)}</p>
      </Card>

      <Card id="lab-limits" title="What this cannot tell you">
        <ul className="mt-3 max-w-[75ch] list-disc space-y-1.5 pl-5 text-sm leading-relaxed text-muted">
          <li>Whether a rule will work from here. A real pattern can stop the day after it is found.</li>
          <li>How many ideas you tried somewhere else first. The bar only rises for searches made here, since you opened this page.</li>
          <li>Why the order of the days mattered. Calm and stormy stretches count as a pattern too, not only prices that trend.</li>
          <li>What dividends and interest would add. Cash waiting between trades earns nothing here, and trades fill at the closing price.</li>
        </ul>
      </Card>
    </div>
  );
}

function NotEnough({ result, source }) {
  return (
    <section className="bg-panel rounded-[28px] p-5 sm:p-6" aria-labelledby="lab-not-enough">
      <h2 id="lab-not-enough" className="text-lg font-bold">Not enough days to judge</h2>
      <p className="mt-2 max-w-[70ch] text-[15px] leading-relaxed text-muted">
        These prices leave {result.days} {result.days === 1 ? "day" : "days"} to test on once the slowest rule has warmed up, and the lab needs{" "}
        {result.daysNeeded}. With fewer, a lucky month would decide the answer.{" "}
        {source === "share"
          ? "Meridian records a share's days from when it was first tracked. For a longer history, download one and use “My file”."
          : "Choose a file that goes back further, or ideas that need less history."}
      </p>
    </section>
  );
}

function Ideas({ chosen, onToggle }) {
  return (
    <fieldset className="mt-5">
      <legend className="text-sm font-semibold mb-2">Ideas to try</legend>
      <div className="grid grid-cols-1 sm:grid-cols-2 gap-2">
        {IDEAS.map((idea) => (
          <label key={idea.key} className="flex items-start gap-3 rounded-2xl bg-panel-2 px-4 py-3 cursor-pointer">
            <input type="checkbox" checked={chosen.includes(idea.key)} onChange={() => onToggle(idea.key)} aria-labelledby={`idea-${idea.key}`} aria-describedby={`idea-${idea.key}-what`} className="mt-1 w-4 h-4 accent-primary" />
            <span>
              <span id={`idea-${idea.key}`} className="block text-[15px] font-semibold">{idea.name}</span>
              <span id={`idea-${idea.key}-what`} className="block text-[13px] text-muted">{idea.what}</span>
            </span>
          </label>
        ))}
      </div>
    </fieldset>
  );
}

/**
 * Tries a trading idea at every ordinary setting, and says whether the best result was a pattern or luck.
 *
 * It opens on a market made with no pattern in it, because that is the lesson: the best of fifty-odd rules looks good
 * even there. Only then is there any reason to doubt the same picture drawn from a real share.
 */
export default function StrategyLab() {
  const [source, setSource] = useState("patternless");
  const [seed, setSeed] = useState(FIRST_MARKET);
  const [tickers, setTickers] = useState(null);
  const [symbol, setSymbol] = useState("");
  const [file, setFile] = useState(null); // { name, prices, column, skipped }
  const [fileError, setFileError] = useState(null);
  const [ideas, setIdeas] = useState(IDEAS.map((idea) => idea.key));
  const [costBps, setCostBps] = useState(COSTS[0].bps);
  const [shown, setShown] = useState(null); // { result, source } — what the results on screen are about
  const [error, setError] = useState(null);
  const [running, setRunning] = useState(false);
  const latest = useRef(0);
  const searched = useRef(new Map()); // prices -> the different searches made of them

  async function run(from = source, marketSeed = seed) {
    const prices = { patternless: { seed: marketSeed }, share: { symbol }, file: { prices: file?.prices } }[from];
    const about = from === "file" ? file : `${from} ${from === "share" ? symbol : marketSeed}`;
    const searches = searched.current.get(about) ?? searched.current.set(about, new Set()).get(about);
    const search = `${[...ideas].sort()} ${costBps}`;
    // Asking for the same search twice is looking again, not trying again.
    const count = new Set(searches).add(search).size;

    const mine = ++latest.current;
    setRunning(true);
    setError(null);
    try {
      const result = await searchLab({ ...prices, families: ideas, costBps, searches: count });
      if (mine !== latest.current) return; // a newer search has been started since
      if (result.verdict !== "NOT_ENOUGH") searches.add(search);
      setShown({ result, source: from });
    } catch (err) {
      if (mine === latest.current) {
        setError(err.message);
        setShown(null);
      }
    } finally {
      if (mine === latest.current) setRunning(false);
    }
  }

  useEffect(() => {
    run();
    getTickers()
      .then((list) => {
        const shares = list.filter((t) => t.assetType !== "CRYPTO");
        setTickers(shares);
        setSymbol((current) => current || (shares.find((t) => t.symbol === "SPY") ?? shares[0])?.symbol || "");
      })
      .catch(() => setTickers([]));
    return () => {
      latest.current++; // the page was left: whatever comes back is nobody's
    };
    // Only when the page opens; after that a search is something you ask for.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  function newMarket() {
    setSeed(seed + 1);
    run("patternless", seed + 1);
  }

  async function chooseFile(e) {
    const picked = e.target.files?.[0];
    e.target.value = ""; // so choosing the same file again, after fixing it, is noticed
    if (!picked) return;
    try {
      setFile({ name: picked.name, ...readPriceFile(await picked.text()) });
      setFileError(null);
    } catch (err) {
      setFile(null);
      setFileError(err.message);
    }
  }

  const toggle = (key) => setIdeas(ideas.includes(key) ? ideas.filter((k) => k !== key) : [...ideas, key]);
  const ready = ideas.length > 0 && (source === "patternless" || (source === "share" ? symbol : file));

  return (
    <div className="space-y-6">
      <section className="bg-panel rounded-[28px] p-5 sm:p-6" aria-labelledby="lab-heading">
        <h2 id="lab-heading" className="text-lg font-bold">Would it have worked, or did you just try enough times?</h2>
        <p className="mt-1 max-w-[75ch] text-sm leading-relaxed text-muted">
          Test a trading idea on past prices. The lab tries every ordinary setting of it, shows you the best, and then checks whether luck alone would have done as well.
        </p>

        <form
          onSubmit={(e) => {
            e.preventDefault();
            if (ready && !running) run();
          }}
        >
          <div className="mt-5 flex flex-wrap items-center gap-x-4 gap-y-2">
            <span className="text-sm font-semibold">Prices</span>
            <Segmented options={SOURCES} value={source} onChange={setSource} label="Where the prices come from" />
          </div>
          <div className="mt-2 text-sm text-muted">
            {source === "patternless" && <p>Five made-up years where every day is a coin toss. No rule can have an edge here, so watch how good the best one looks.</p>}
            {source === "share" &&
              (tickers?.length === 0 ? (
                <p>No shares are being tracked yet.</p>
              ) : (
                <>
                  <label className="inline-flex items-center gap-2">
                    Share
                    <PillSelect value={symbol} onChange={(e) => setSymbol(e.target.value)}>
                      {(tickers ?? []).map((t) => (
                        <option key={t.symbol} value={t.symbol}>{t.symbol} · {t.name}</option>
                      ))}
                    </PillSelect>
                  </label>
                  {inDemo() && (
                    <p className="mt-2 max-w-[75ch]">
                      The demo's prices are made up, so nothing found here says anything about the real company.
                    </p>
                  )}
                </>
              ))}
            {source === "file" && (
              <div>
                <label className="inline-flex h-10 cursor-pointer items-center rounded-full bg-panel-2 px-4 font-semibold text-bone focus-within:ring-2 focus-within:ring-accent">
                  {file ? "Choose another file" : "Choose a CSV file"}
                  <input type="file" accept=".csv,text/csv,text/plain" onChange={chooseFile} className="sr-only" aria-describedby="lab-file-help" />
                </label>
                <p id="lab-file-help" className="mt-2">
                  {file
                    ? `${file.name}: ${file.prices.length.toLocaleString("en-GB")} days from the “${file.column}” column${file.skipped ? `, ${file.skipped} rows without a date and a price left out` : ""}.`
                    : "It needs a Date column and a Close column. An Adj Close column is used instead when there is one. The prices are only used for the search and are not kept."}
                </p>
                {fileError && <p role="alert" className="mt-2 text-loss">{fileError}</p>}
              </div>
            )}
          </div>

          <Ideas chosen={ideas} onToggle={toggle} />

          <div className="mt-5 flex flex-wrap items-center justify-between gap-4">
            <label className="flex flex-wrap items-center gap-2 text-sm text-muted">
              Cost of each buy or sell
              <PillSelect value={costBps} onChange={(e) => setCostBps(Number(e.target.value))}>
                {COSTS.map((c) => (
                  <option key={c.bps} value={c.bps}>{c.label}</option>
                ))}
              </PillSelect>
            </label>
            <div className="flex flex-wrap gap-2">
              {source === "patternless" && (
                <button type="button" onClick={newMarket} disabled={running || ideas.length === 0} className="h-11 px-5 rounded-full bg-panel-2 text-[15px] font-semibold hover:brightness-110 disabled:opacity-50">
                  Make a new market
                </button>
              )}
              <button type="submit" disabled={!ready || running} className="h-11 px-6 rounded-full bg-primary text-on-primary text-[15px] font-semibold hover:brightness-110 disabled:opacity-50">
                {running ? "Searching…" : "Run the search"}
              </button>
            </div>
          </div>
          {ideas.length === 0 && <p className="mt-2 text-sm text-loss">Choose at least one idea.</p>}
        </form>
      </section>

      <p className="sr-only" role="status">
        {running ? "Searching" : shown ? (shown.result.luck ? verdictInWords(shown.result, shown.source === "patternless").title : "Not enough days to judge") : ""}
      </p>
      {error && (
        <div role="alert" className="bg-panel rounded-[28px] p-5 sm:p-6">
          <p className="text-[15px]">{error}</p>
          <button type="button" onClick={() => run()} disabled={!ready || running} className="mt-3 h-10 px-5 rounded-full bg-panel-2 text-sm font-semibold disabled:opacity-50">
            Try again
          </button>
        </div>
      )}
      {!shown && !error && <Skeleton className="h-[420px] w-full rounded-[28px]" />}
      {shown && (
        <div aria-busy={running} className={running ? "opacity-50 transition-opacity" : "transition-opacity"}>
          {shown.result.verdict === "NOT_ENOUGH" ? (
            <NotEnough result={shown.result} source={shown.source} />
          ) : (
            <Results result={shown.result} patternless={shown.source === "patternless"} />
          )}
        </div>
      )}
    </div>
  );
}
