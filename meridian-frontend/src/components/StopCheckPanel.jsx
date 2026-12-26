import { useEffect, useState } from "react";
import { getStopCheck } from "../lib/api";
import Icon from "./Icon";
import Skeleton from "./Skeleton";

const HORIZONS = [5, 20, 60];

const money = (value) =>
  value == null ? "—" : value.toLocaleString("en-US", { style: "currency", currency: "USD" });

const percent = (value) => (value == null ? "—" : `${value.toFixed(0)}%`);

/**
 * Two answers to one question, side by side, because where they disagree is the point.
 *
 * The model has thinner tails than any real share, so it is a floor. The record assumes nothing
 * about the shape of anything and is the figure to believe. Showing only one of them would either
 * hide that the model understates, or hide that the record is a small sample.
 */
function Chances({ stop }) {
  return (
    <div className="mt-2 grid grid-cols-2 gap-3 text-xs">
      <div>
        <span className="text-dim">On its own record</span>
        <p className="text-base font-bold tabular-nums">
          {percent(stop.historicalChance)}
          {stop.windows > 0 && <span className="ml-1 text-xs font-normal text-dim">of {stop.windows} stretches</span>}
        </p>
      </div>
      <div>
        <span className="text-dim">On a random walk</span>
        <p className="text-base font-bold tabular-nums">{percent(stop.modelChance)}</p>
      </div>
    </div>
  );
}

function StopRow({ stop }) {
  return (
    <div className={`rounded-2xl p-4 ${stop.insideTheNoise ? "bg-loss/15" : "bg-black/15"}`}>
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <h3 className="text-sm font-semibold">
          {stop.symbol}
          <span className="ml-2 text-xs font-normal text-dim">{stop.name}</span>
        </h3>
        <span className="text-xs tabular-nums text-dim">
          stop {money(stop.stopPrice)} · {stop.awayPercent?.toFixed(1)}% below {money(stop.price)}
        </span>
      </div>

      <Chances stop={stop} />

      <p className="mt-2 text-xs leading-relaxed text-dim">{stop.verdict}</p>

      {stop.tailsMatter && (
        <p className="mt-2 flex gap-1.5 text-xs text-dim">
          <Icon name="info" className="mt-0.5 size-3.5 shrink-0" aria-hidden="true" />
          <span>
            This share has reached that far more often than a random walk allows for. Its falls arrive in bigger
            pieces than the model assumes, so take the record over the model here.
          </span>
        </p>
      )}
    </div>
  );
}

/**
 * Whether the stops you have set are far enough away to survive each share's own movement.
 *
 * A stop inside the range a share routinely covers is not protection; it is a near-certain exit at
 * a time nothing has gone wrong. The trade closes, the price carries on where it was going, and the
 * loss gets put down to bad luck rather than to arithmetic.
 *
 * The panel does not tell anybody where to put a stop. A stop that is often touched may be exactly
 * where it should be if being wrong early is what you are paying for. What it rules out is a stop
 * that gets taken out by a quiet week.
 */
export default function StopCheckPanel({ refreshKey }) {
  const [days, setDays] = useState(20);
  const [data, setData] = useState(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    let live = true;
    getStopCheck(days)
      .then((d) => live && (setData(d), setFailed(false)))
      .catch(() => live && setFailed(true));
    return () => {
      live = false;
    };
  }, [refreshKey, days]);

  // Nothing to say when no order carries a stop, and an empty panel is worse than no panel.
  if (failed || (data && data.stops.length === 0)) return null;

  return (
    <section className="bg-panel rounded-[28px] p-5 sm:p-6" aria-labelledby="stops-heading">
      <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
        <h2 id="stops-heading" className="text-lg font-bold">
          Are your stops inside the noise?
        </h2>
        <div className="flex gap-1" role="group" aria-label="Holding period">
          {HORIZONS.map((option) => (
            <button
              key={option}
              type="button"
              onClick={() => setDays(option)}
              aria-pressed={days === option}
              className={`rounded-full px-3 py-1 text-xs font-semibold tabular-nums ${
                days === option ? "bg-white/20" : "bg-black/20 text-dim hover:bg-black/30"
              }`}
            >
              {option}d
            </button>
          ))}
        </div>
      </div>

      {!data ? (
        <Skeleton className="h-40 w-full" />
      ) : (
        <>
          <p className="text-base">{data.headline}</p>

          <div className="mt-4 grid gap-3">
            {data.stops.map((stop) => (
              <StopRow key={stop.orderId} stop={stop} />
            ))}
          </div>

          <p className="mt-4 border-t border-white/10 pt-3 text-xs leading-relaxed text-dim">{data.limitation}</p>
        </>
      )}
    </section>
  );
}
