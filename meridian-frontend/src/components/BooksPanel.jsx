import { useCallback, useEffect, useState } from "react";
import { checkBooks } from "../lib/api";
import { formatMoney } from "../lib/formatMoney";
import Icon from "./Icon";
import Skeleton from "./Skeleton";

const figure = (item, value) => {
  const currency = /^([A-Z]{3}) balance/.exec(item)?.[1];
  return currency ? formatMoney(value, currency) : String(value);
};

// Says whether every balance equals what its history adds up to, worked out by the server each time.
export default function BooksPanel({ refreshKey }) {
  const [state, setState] = useState({ status: "loading" });
  const [asked, setAsked] = useState(0);

  useEffect(() => {
    let live = true;
    checkBooks()
      .then((result) => live && setState({ status: "done", result }))
      .catch(() => live && setState({ status: "failed" }));
    return () => {
      live = false;
    };
  }, [refreshKey, asked]);

  const again = useCallback(() => {
    setState({ status: "loading" });
    setAsked((n) => n + 1);
  }, []);

  const { status, result } = state;
  return (
    <section className="bg-panel rounded-[28px] p-5" aria-labelledby="books-heading">
      <h2 id="books-heading" className="text-lg font-bold mb-3">Does it add up?</h2>
      <div role="status">
        {status === "loading" && <Skeleton className="h-10 w-full" />}
        {status === "failed" && <p className="text-[13px] text-muted">The check didn't run. Your balances haven't changed.</p>}
        {status === "done" && result.balanced && (
          <div className="flex gap-3">
            <span className="w-9 h-9 rounded-full bg-gain-dim text-gain flex items-center justify-center shrink-0">
              <Icon name="check" size={17} strokeWidth={2.4} />
            </span>
            <p className="text-[13px] text-muted">
              <span className="block text-sm font-medium text-bone">Every balance matches its history</span>
              {result.entriesChecked === 0
                ? "There is nothing in the history yet."
                : `Added up again from ${result.entriesChecked.toLocaleString("en-US")} ${result.entriesChecked === 1 ? "entry" : "entries"}.`}
            </p>
          </div>
        )}
        {status === "done" && !result.balanced && (
          <>
            <p className="text-sm font-medium text-loss mb-2">
              {result.differences.length === 1 ? "One figure doesn't" : `${result.differences.length} figures don't`} match the history
            </p>
            <ul className="space-y-2">
              {result.differences.map((d) => (
                <li key={d.item} className="text-[13px]">
                  <span className="block font-medium">{d.item}</span>
                  <span className="text-muted">
                    Shown as {figure(d.item, d.recorded)}, but the history adds up to {figure(d.item, d.expected)}
                  </span>
                </li>
              ))}
            </ul>
          </>
        )}
      </div>
      {status !== "loading" && (
        <button type="button" onClick={again} className="mt-4 text-[13px] font-medium text-accent hover:underline">
          Check again
        </button>
      )}
    </section>
  );
}
