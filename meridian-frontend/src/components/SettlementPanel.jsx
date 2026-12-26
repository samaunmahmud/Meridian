import { useEffect, useState } from "react";
import { getSettlement } from "../lib/api";
import { formatMoney } from "../lib/formatMoney";
import Icon from "./Icon";
import Skeleton from "./Skeleton";
import Stat from "./Stat";

function day(date) {
  if (!date) return "—";
  return new Date(`${date}T12:00:00Z`).toLocaleDateString("en-GB", { day: "numeric", month: "short", year: "numeric" });
}

function when(daysAway) {
  if (daysAway <= 0) return "today";
  if (daysAway === 1) return "tomorrow";
  return `in ${daysAway} days`;
}

function PendingRow({ pending }) {
  return (
    <li className="flex items-center justify-between gap-3 py-2.5">
      <span className="min-w-0">
        <span className="text-sm font-semibold">{pending.symbol}</span>
        <span className="text-xs text-dim block mt-0.5">
          Sold {day(pending.tradeDate)} · lands {day(pending.settlementDate)}
        </span>
      </span>
      <span className="text-right shrink-0">
        <span className="font-mono text-sm">{formatMoney(pending.amount, pending.currency)}</span>
        <span className="text-xs text-muted block mt-0.5">{when(pending.daysAway)}</span>
      </span>
    </li>
  );
}

function ViolationRow({ violation }) {
  return (
    <li className="flex gap-3 py-3">
      <span aria-hidden="true" className="shrink-0 grid place-items-center w-7 h-7 rounded-full bg-accent-dim text-accent">
        <Icon name="info" size={14} strokeWidth={2.2} />
      </span>
      <div className="min-w-0">
        <div className="text-sm font-semibold">
          {violation.symbol}
          <span className="ml-2 text-xs font-medium text-muted">{day(violation.tradeDate)}</span>
        </div>
        <p className="text-xs text-muted mt-0.5">
          Bought with {formatMoney(violation.unsettledUsed, violation.currency)} that had not arrived, then sold
          before it did. The money landed {day(violation.fundsSettleOn)}; waiting until then would have been fine.
        </p>
      </div>
    </li>
  );
}

// What the account's cash is really worth once settlement is taken into account: how much has arrived, how much
// is still on its way, and any sale that closed a position bought with money that had not landed yet. Meridian
// fills and pays instantly, so none of this holds an order up — it is what a real cash account would have made
// of the same trades.
export default function SettlementPanel({ refreshKey }) {
  const [data, setData] = useState(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    let live = true;
    getSettlement()
      .then((report) => live && (setData(report), setFailed(false)))
      .catch(() => live && setFailed(true));
    return () => {
      live = false;
    };
  }, [refreshKey]);

  if (failed && !data) {
    return (
      <section className="bg-panel rounded-[28px] p-5 sm:p-6" aria-labelledby="settlement-heading">
        <h2 id="settlement-heading" className="text-lg font-bold mb-2">
          Settlement
        </h2>
        <p className="text-sm text-muted">Couldn&apos;t work out what has settled just now. It will be here next time this loads.</p>
      </section>
    );
  }

  const cash = data?.currencies ?? [];
  const waiting = data?.pending ?? [];
  const violations = data?.violations ?? [];

  return (
    <section className="bg-panel rounded-[28px] p-5 sm:p-6" aria-labelledby="settlement-heading">
      <div className="flex items-baseline justify-between mb-1 gap-3">
        <h2 id="settlement-heading" className="text-lg font-bold">
          Settlement
        </h2>
        {data && <span className="text-[13px] text-muted">as of {day(data.asOf)}</span>}
      </div>
      <p className="text-xs text-dim mb-4">
        A sale&apos;s money arrives a day after the trade, not on the fill. Meridian pays you straight away; this is
        what a real cash account would be holding back.
      </p>

      {!data ? (
        <div className="grid grid-cols-2 gap-3">
          {[0, 1].map((i) => (
            <Skeleton key={i} className="h-20" />
          ))}
        </div>
      ) : cash.length === 0 ? (
        <p className="text-sm text-muted">Nothing to settle yet. Once you sell something, its money will show here until it lands.</p>
      ) : (
        <>
          <dl className="grid grid-cols-2 gap-3">
            {cash.map((entry) => (
              <Stat
                key={entry.currency}
                label={`${entry.currency} settled`}
                value={formatMoney(entry.settled, entry.currency)}
                sub={
                  entry.unsettled > 0
                    ? `${formatMoney(entry.unsettled, entry.currency)} still on its way`
                    : "All of it has arrived"
                }
              />
            ))}
          </dl>

          {data.restrictedUntil && (
            <p role="status" className="mt-4 text-sm rounded-2xl bg-accent-dim text-accent p-3.5">
              Three good faith violations inside a year. A real broker would ask you to pay cash up front for every
              opening trade until {day(data.restrictedUntil)}.
            </p>
          )}

          {waiting.length > 0 && (
            <div className="mt-5">
              <h3 className="text-sm font-semibold mb-1">On its way</h3>
              <ul className="divide-y divide-line">
                {waiting.map((pending) => (
                  <PendingRow key={pending.orderId} pending={pending} />
                ))}
              </ul>
            </div>
          )}

          {violations.length > 0 && (
            <div className="mt-5">
              <h3 className="text-sm font-semibold mb-1">
                Good faith violations
                <span className="ml-2 text-xs font-medium text-muted">
                  {data.violationsInYear} in the last year
                </span>
              </h3>
              <ul className="divide-y divide-line">
                {violations.map((violation) => (
                  <ViolationRow key={violation.sellOrderId} violation={violation} />
                ))}
              </ul>
            </div>
          )}
        </>
      )}
    </section>
  );
}
