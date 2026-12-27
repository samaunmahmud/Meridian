import { useEffect, useState } from "react";
import { getConcentration } from "../lib/api";
import Icon from "./Icon";
import Skeleton from "./Skeleton";

const money = (value) =>
  value == null ? "—" : value.toLocaleString("en-US", { style: "currency", currency: "USD" });

const percent = (value) => (value == null ? "—" : `${value.toFixed(1)}%`);

/**
 * The range, stated as a range.
 *
 * Quoting the midpoint here would be the whole mistake this panel exists to avoid: it would read
 * as a measurement when it is an interval, and the interval is usually wide.
 */
function Spread({ data }) {
  return (
    <div className="rounded-2xl bg-panel-2 p-4">
      <span className="text-xs text-dim">Your money behaves like</span>
      {/* One text node, not a number and a styled "to" either side of it. A screen reader reads
          "3.0 to 7.1 separate companies" as a phrase rather than three loose fragments. */}
      <p className="text-3xl font-bold tabular-nums">
        {data.certain
          ? data.holdsAtLeast.toFixed(1)
          : `${data.holdsAtLeast.toFixed(1)} to ${data.holdsAtMost.toFixed(1)}`}{" "}
        <span className="ml-2 text-sm font-normal text-dim">
          separate {data.certain && data.holdsAtLeast === 1 ? "company" : "companies"}
        </span>
      </p>
      <p className="mt-1 text-xs text-dim">
        across {data.positions} {data.positions === 1 ? "position" : "positions"}
        {!data.certain && ` · ${percent(data.unattributed)} of it is in parts of funds nobody has loaded`}
      </p>
    </div>
  );
}

function ExposureRow({ exposure, widest }) {
  const width = widest > 0 ? Math.max(2, (exposure.share / widest) * 100) : 0;
  return (
    <li className="py-2">
      <div className="flex items-baseline justify-between gap-2 text-sm">
        <span className="font-semibold">
          {exposure.symbol}
          <span className="ml-2 text-xs font-normal text-dim">{exposure.name}</span>
          {exposure.twice && (
            <span className="ml-2 inline-block whitespace-nowrap rounded-full bg-panel-2 px-2 py-0.5 text-[10px] font-semibold uppercase tracking-wide">
              held twice
            </span>
          )}
        </span>
        <span className="shrink-0 whitespace-nowrap tabular-nums">
          <span className="text-dim">at least </span>
          {percent(exposure.share)}
        </span>
      </div>
      <div className="mt-1.5 h-1.5 overflow-hidden rounded-full bg-panel-2">
        <div className="h-full rounded-full bg-primary" style={{ width: `${width}%` }} />
      </div>
      {exposure.twice && (
        <p className="mt-1 text-xs text-dim tabular-nums">
          {money(exposure.direct)} bought on its own · {money(exposure.inside)} again inside a fund
        </p>
      )}
    </li>
  );
}

/**
 * What the portfolio actually owns, once the funds in it are opened up.
 *
 * The position list is the thing being corrected here. Someone holding a broad index fund and the
 * three shares they liked usually owns those three twice, and no amount of reading the list shows
 * it. The risk panel cannot see it either: that reads price histories, and two price series never
 * reveal that one of them contains the other.
 *
 * Nothing on this screen is a single number. Published constituent lists stop at the top holdings,
 * so a company's share is a floor and the effective holdings figure is an interval. Showing a
 * midpoint instead would turn "we cannot see three quarters of this fund" into a measurement.
 */
export default function ConcentrationPanel({ refreshKey }) {
  const [data, setData] = useState(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    let live = true;
    getConcentration()
      .then((d) => live && (setData(d), setFailed(false)))
      .catch(() => live && setFailed(true));
    return () => {
      live = false;
    };
  }, [refreshKey]);

  // An account holding nothing has nothing to see through, and an empty panel is worse than none.
  if (failed || (data && data.positions === 0)) return null;

  const widest = data?.exposures?.[0]?.share ?? 0;

  return (
    <section className="bg-panel rounded-[28px] p-5 sm:p-6" aria-labelledby="concentration-heading">
      <h2 id="concentration-heading" className="mb-4 text-lg font-bold">
        What do you actually own?
      </h2>

      {!data ? (
        <Skeleton className="h-56 w-full" />
      ) : (
        <>
          {/* The finding, not the headline: the block below already says the range in large type,
              and printing the headline here would say the same sentence twice. */}
          {data.finding && <p className="text-base">{data.finding}</p>}

          <div className={data.finding ? "mt-4" : ""}>
            <Spread data={data} />
          </div>

          {data.exposures.length > 0 && (
            <ul className="mt-4 divide-y divide-line">
              {data.exposures.map((exposure) => (
                <ExposureRow key={exposure.symbol} exposure={exposure} widest={widest} />
              ))}
            </ul>
          )}

          {data.overlaps.length > 0 && (
            <div className="mt-4 rounded-2xl bg-panel-2 p-4">
              <h3 className="text-sm font-semibold">Funds holding the same things</h3>
              <ul className="mt-2 space-y-1 text-xs text-dim">
                {data.overlaps.map((overlap) => (
                  <li key={`${overlap.one}-${overlap.other}`} className="tabular-nums">
                    {overlap.one} and {overlap.other} share at least {percent(overlap.atLeastShared)} by weight
                  </li>
                ))}
              </ul>
            </div>
          )}

          {data.funds.length > 0 && (
            <div className="mt-4 text-xs text-dim">
              <h3 className="font-semibold text-muted">How much of each fund is on record</h3>
              <ul className="mt-2 space-y-1">
                {data.funds.map((fund) => (
                  <li key={fund.symbol} className="tabular-nums">
                    {fund.symbol}:{" "}
                    {fund.companies === 0
                      ? "nothing loaded, so all of it counts as unseen"
                      : `${percent(fund.covered)} of it, ${fund.companies} ${
                          fund.companies === 1 ? "company" : "companies"
                        }, published ${fund.asOf}`}
                  </li>
                ))}
              </ul>
            </div>
          )}

          <p className="mt-4 flex gap-1.5 border-t border-line pt-3 text-xs leading-relaxed text-dim">
            <Icon name="info" className="mt-0.5 size-3.5 shrink-0" aria-hidden="true" />
            <span>{data.limitation}</span>
          </p>
        </>
      )}
    </section>
  );
}
