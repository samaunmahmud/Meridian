import { useEffect, useState } from "react";
import { getRealReturn } from "../lib/api";
import Icon from "./Icon";
import Skeleton from "./Skeleton";

const BENCHMARK = "SPY";

const money = (value) =>
  value == null ? "—" : value.toLocaleString("en-US", { style: "currency", currency: "USD", maximumFractionDigits: 0 });

const rate = (value) => (value == null ? "—" : `${value >= 0 ? "+" : ""}${value.toFixed(2)}%`);

/**
 * One of the three numbers, with what it answers written underneath it.
 *
 * The label matters more than the figure here. Somebody who reads two of these as the same
 * quantity will draw the wrong conclusion from the difference, which is the whole problem this
 * panel exists to fix.
 */
function Figure({ title, question, value, tone = "", footnote }) {
  return (
    <div className="rounded-2xl bg-black/15 p-4">
      <h3 className="text-sm font-semibold">{title}</h3>
      <p className={`mt-1 text-2xl font-bold tabular-nums ${tone}`}>{value}</p>
      <p className="mt-1 text-xs text-dim">{question}</p>
      {footnote && <p className="mt-2 text-xs text-dim tabular-nums">{footnote}</p>}
    </div>
  );
}

/**
 * What your money actually earned.
 *
 * A fund reports a time-weighted return, which strips out the effect of money arriving and
 * leaving, because a manager cannot be judged on when their clients deposit. You are not a fund
 * manager. The rate your own capital compounded at is a different number, and it is the one you
 * were asking for.
 *
 * The panel will not call the difference between them a score for your timing. Paying in regularly
 * produces that difference by itself, which is exactly why the widely quoted behaviour-gap figures
 * are disputed. The comparison it does make is your money against the same money, on the same
 * days, in the index — because that holds the timing identical and leaves only the decisions.
 */
export default function RealReturnPanel({ refreshKey }) {
  const [data, setData] = useState(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    let live = true;
    getRealReturn(BENCHMARK)
      .then((d) => live && (setData(d), setFailed(false)))
      .catch(() => live && setFailed(true));
    return () => {
      live = false;
    };
  }, [refreshKey]);

  if (failed && !data) return null;

  const difference = data?.matched?.difference;

  return (
    <section className="bg-panel rounded-[28px] p-5 sm:p-6" aria-labelledby="real-return-heading">
      <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
        <h2 id="real-return-heading" className="text-lg font-bold">
          What your money earned
        </h2>
        {data && (
          <span className="text-xs text-dim tabular-nums">
            {data.from} to {data.to}
          </span>
        )}
      </div>

      {!data ? (
        <Skeleton className="h-48 w-full" />
      ) : (
        <>
          <p className="text-base">{data.headline}</p>

          <div className="mt-4 grid gap-3 sm:grid-cols-3">
            <Figure
              title="Your money"
              question="What your own capital compounded at, counting every payment in on the day you made it."
              value={rate(data.moneyWeighted)}
              tone={data.moneyWeighted == null ? "" : data.moneyWeighted >= 0 ? "text-gain" : "text-loss"}
              footnote={`${money(data.paidIn)} in · ${money(data.takenOut)} out · ${money(data.nowWorth)} now`}
            />
            <Figure
              title="The investments"
              question="How the holdings themselves did, with the effect of money going in and out taken out. This is the number a fund would report."
              value={rate(data.timeWeighted)}
              tone={data.timeWeighted == null ? "" : data.timeWeighted >= 0 ? "text-gain" : "text-loss"}
            />
            <Figure
              title={`The same money in ${data.matched?.symbol ?? BENCHMARK}`}
              question="Your exact payments, on your exact days, bought into the index instead. The only like-for-like comparison on this panel."
              value={rate(data.matched?.moneyWeighted)}
              tone={data.matched?.moneyWeighted == null ? "" : data.matched.moneyWeighted >= 0 ? "text-gain" : "text-loss"}
              footnote={data.matched?.wouldBeWorth == null ? null : `would be worth ${money(data.matched.wouldBeWorth)}`}
            />
          </div>

          {difference != null && (
            // Each figure above is coloured by its own sign. The verdict belongs here, on the one
            // comparison that holds the timing of contributions identical.
            <p className="mt-4 text-sm">
              <span className="font-semibold">Against the same money in {data.matched.symbol}: </span>
              <span className={`tabular-nums ${difference >= 0 ? "text-gain" : "text-loss"}`}>
                {difference >= 0 ? "+" : ""}
                {difference.toFixed(2)} points a year
              </span>
              <span className="text-dim">
                {" "}— the only comparison here that holds your payments and their dates identical on both sides.
              </span>
            </p>
          )}

          <p className="mt-3 text-sm">
            <span className="font-semibold">Made so far: </span>
            <span className={`tabular-nums ${data.profit >= 0 ? "text-gain" : "text-loss"}`}>{money(data.profit)}</span>
            <span className="text-dim"> — what came out, plus what is left, less what went in. This one is arithmetic and never fails.</span>
          </p>

          {data.notes.length > 0 && (
            <ul className="mt-4 space-y-2">
              {data.notes.map((note) => (
                <li key={note} className="flex gap-2 text-xs text-dim">
                  <Icon name="info" className="mt-0.5 size-3.5 shrink-0" aria-hidden="true" />
                  <span>{note}</span>
                </li>
              ))}
            </ul>
          )}
        </>
      )}
    </section>
  );
}
