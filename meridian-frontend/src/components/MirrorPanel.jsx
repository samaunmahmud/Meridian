import { useEffect, useState } from "react";
import { getMirror } from "../lib/api";
import Icon from "./Icon";
import Skeleton from "./Skeleton";

const pct = (value) => `${value >= 0 ? "+" : ""}${(value * 100).toFixed(1)}%`;

/** A ratio with a bar either side of 1, so "more readily" is something you see, not something you read. */
function Lean({ ratio, reference }) {
  if (ratio == null) return null;
  // The scale runs to 3; past that the bar is full and the number carries the rest.
  const span = Math.min(Math.abs(Math.log(ratio) / Math.log(3)), 1);
  const biased = ratio > 1;
  return (
    <div className="mt-3">
      <div className="relative h-2 rounded-full bg-black/20" role="img"
           aria-label={`A ratio of ${ratio.toFixed(2)}, against ${reference} across 10,000 real accounts`}>
        <div className="absolute inset-y-0 left-1/2 w-px bg-white/30" />
        <div
          className={`absolute inset-y-0 rounded-full ${biased ? "bg-loss" : "bg-gain"}`}
          style={biased ? { left: "50%", width: `${span * 50}%` } : { right: "50%", width: `${span * 50}%` }}
        />
      </div>
      <div className="mt-1 flex justify-between text-xs text-dim">
        <span>cuts losses sooner</span>
        <span>even</span>
        <span>takes gains sooner</span>
      </div>
    </div>
  );
}

/** A figure with the evidence under it, and the p-value stated rather than implied. */
function Finding({ title, value, pValue, significant, children, summary }) {
  return (
    <div className="rounded-2xl bg-black/15 p-4">
      <div className="flex items-baseline justify-between gap-3">
        <h3 className="text-sm font-semibold">{title}</h3>
        {value != null && <span className="text-xl font-bold tabular-nums">{value}</span>}
      </div>
      {children}
      <p className="mt-2 text-sm text-dim">{summary}</p>
      {pValue != null && (
        <p className="mt-1 text-xs text-dim">
          {significant
            ? `Unlikely to be chance (p = ${pValue < 0.001 ? "<0.001" : pValue.toFixed(3)}).`
            : `Could be chance (p = ${pValue.toFixed(3)}); not enough trading to be sure.`}
        </p>
      )}
    </div>
  );
}

/**
 * What your own trade log says about how you trade.
 *
 * Every paper platform shows a profit and loss, which is the one thing a simulator teaches badly.
 * This shows the behaviour behind it, measured against the clinician of this field: Odean's 1998
 * study of 10,000 brokerage accounts.
 *
 * Every figure carries its p-value, because a behaviour report that cannot be checked is a
 * horoscope — and when there is not enough trading to say anything, it says that instead.
 */
export default function MirrorPanel({ refreshKey }) {
  const [data, setData] = useState(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    let live = true;
    getMirror()
      .then((d) => live && (setData(d), setFailed(false)))
      .catch(() => live && setFailed(true));
    return () => {
      live = false;
    };
  }, [refreshKey]);

  if (failed && !data) return null;

  return (
    <section className="bg-panel rounded-[28px] p-5 sm:p-6" aria-labelledby="mirror-heading">
      <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
        <h2 id="mirror-heading" className="text-lg font-bold">
          How you trade
        </h2>
      </div>

      {!data ? (
        <Skeleton className="h-48 w-full" />
      ) : (
        <>
          <p className="text-base">{data.headline}</p>

          <div className="mt-4 grid gap-3 sm:grid-cols-2">
            <Finding
              title="Taking gains against taking losses"
              value={data.disposition.ratio == null ? null : `${data.disposition.ratio.toFixed(2)}×`}
              pValue={data.disposition.gainsAvailable > 0 ? data.disposition.pValue : null}
              significant={data.disposition.significant}
              summary={data.disposition.summary}
            >
              <Lean ratio={data.disposition.ratio} reference={data.disposition.reference} />
              {data.disposition.gainsAvailable > 0 && (
                <p className="mt-2 text-xs text-dim tabular-nums">
                  {data.disposition.gainsRealised} of {data.disposition.gainsAvailable} gains taken ·{" "}
                  {data.disposition.lossesRealised} of {data.disposition.lossesAvailable} losses taken ·{" "}
                  {data.disposition.saleDays} selling days
                </p>
              )}
            </Finding>

            <Finding
              title="How long you hold them"
              value={
                data.holdTimes.ratio == null || data.holdTimes.winners < 3 || data.holdTimes.losers < 3
                  ? null
                  : `${data.holdTimes.ratio.toFixed(1)}×`
              }
              pValue={data.holdTimes.winners >= 3 && data.holdTimes.losers >= 3 ? data.holdTimes.pValue : null}
              significant={data.holdTimes.significant}
              summary={data.holdTimes.summary}
            />

            <Finding
              title="What happened next"
              value={data.whatHappenedNext.cost == null ? null : pct(data.whatHappenedNext.cost)}
              summary={data.whatHappenedNext.summary}
            />

            <Finding
              title="How much you trade"
              value={`${data.activity.turnover.toFixed(1)}×`}
              summary={data.activity.summary}
            />
          </div>

          {/* Said every time, not buried: it is the one thing this measurement cannot reach. */}
          <p className="mt-4 flex items-start gap-2 text-xs text-dim">
            <Icon name="info" className="mt-0.5 shrink-0" />
            <span>{data.limitation}</span>
          </p>
        </>
      )}
    </section>
  );
}
