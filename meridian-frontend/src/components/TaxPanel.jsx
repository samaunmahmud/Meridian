import { useEffect, useState } from "react";
import { getTaxReport } from "../lib/api";
import { downloadCsv, toCsv } from "../lib/csv";
import { formatMoney } from "../lib/formatMoney";
import Icon from "./Icon";
import Segmented from "./Segmented";
import Skeleton from "./Skeleton";
import TickerAvatar from "./TickerAvatar";

const pounds = (value) => formatMoney(value, "GBP");
const signed = (value) => `${value > 0 ? "+" : value < 0 ? "−" : ""}${pounds(Math.abs(value))}`;
const tone = (value) => (value > 0 ? "text-gain" : value < 0 ? "text-loss" : "");
const yearName = (year) => year.replace("-", "–");
// These are calendar dates, not moments, so they must not shift with the reader's time zone.
const day = (date, withYear) => new Date(`${date}T00:00:00Z`).toLocaleDateString("en-GB", { timeZone: "UTC", day: "numeric", month: "long", year: withYear ? "numeric" : undefined });
const count = (n) => `${n} ${n === 1 ? "share" : "shares"}`;

const MATCHED = {
  SAME_DAY: () => "bought the same day",
  THIRTY_DAYS: (m) => `bought back on ${day(m.boughtOn)}`,
  POOL: () => "at your average cost",
};

function Allowance({ report }) {
  const { net, allowance, taxable, basicTax, higherTax, basicRate, higherRate } = report;
  if (net < 0) {
    return (
      <p className="text-sm text-muted">
        <span className="block text-bone text-xl font-semibold mb-1">A loss of {pounds(-net)} overall</span>
        No tax to pay. A real loss can be reported to HMRC and taken off gains in later years.
      </p>
    );
  }
  if (allowance == null) {
    return (
      <p className="text-sm text-muted">
        <span className="block text-bone text-xl font-semibold mb-1">A gain of {pounds(net)}</span>
        Meridian doesn't have this year's allowance and rates yet, so it can't say what tax would be due.
      </p>
    );
  }
  const used = Math.min(net, allowance);
  return (
    <div>
      <p id="allowance-used" className="text-xl font-semibold">
        {pounds(used)} <span className="text-sm font-normal text-muted">of your {pounds(allowance)} tax-free allowance used</span>
      </p>
      <div role="meter" aria-labelledby="allowance-used" aria-valuemin={0} aria-valuemax={allowance} aria-valuenow={used} aria-valuetext={`${pounds(used)} of ${pounds(allowance)}`}
        className="h-3 rounded-full bg-panel-2 overflow-hidden mt-3">
        <div className="h-full rounded-full bg-primary" style={{ width: `${(used / allowance) * 100}%` }} />
      </div>
      <p className="text-sm text-muted mt-3">
        {taxable > 0
          ? `${pounds(taxable)} is over the allowance. The tax would be between ${pounds(basicTax)} (${basicRate}%) and ${pounds(higherTax)} (${higherRate}%), depending on your income.`
          : `No tax to pay. You could make ${pounds(allowance - net)} more in gains before ${day(report.to, true)} and still owe nothing.`}
      </p>
    </div>
  );
}

function Sale({ sale }) {
  return (
    <li>
      <details className="group">
        <summary className="flex items-center gap-3 p-2 -mx-2 rounded-2xl cursor-pointer list-none [&::-webkit-details-marker]:hidden hover:bg-panel-2 transition-colors">
          <TickerAvatar symbol={sale.symbol} size={36} />
          <span className="flex-1 min-w-0">
            <span className="block text-sm font-semibold">{sale.symbol}</span>
            <span className="block text-xs text-muted">Sold {sale.quantity} on {day(sale.date)}</span>
          </span>
          <span className={`font-mono text-sm font-medium ${tone(sale.gain)}`}>{signed(sale.gain)}</span>
          <Icon name="right" size={14} className="text-dim transition-transform group-open:rotate-90" />
        </summary>
        <dl className="text-[13px] pl-12 pr-6 pt-1 pb-3 space-y-1.5">
          <div className="flex justify-between gap-4">
            <dt className="text-muted">Sold for</dt>
            <dd className="font-mono whitespace-nowrap">{pounds(sale.proceeds)}</dd>
          </div>
          {sale.matches.map((m) => (
            <div key={`${m.rule}${m.boughtOn}`} className="flex justify-between gap-4">
              <dt className="text-muted">{count(m.quantity)} {MATCHED[m.rule]?.(m) ?? "matched"}</dt>
              <dd className="font-mono whitespace-nowrap">−{pounds(m.cost)}</dd>
            </div>
          ))}
          <div className="flex justify-between gap-4">
            <dt className="text-muted">Commission to sell</dt>
            <dd className="font-mono whitespace-nowrap">−{pounds(sale.fee)}</dd>
          </div>
        </dl>
      </details>
    </li>
  );
}

function exportSales(report) {
  // One line for each match, because that is the working HMRC asks to see.
  const rows = report.sales.flatMap((s) => s.matches.map((m, i) => ({ ...s, m, first: i === 0 })));
  downloadCsv(`meridian-uk-gains-${report.year}.csv`, toCsv(rows, [
    ["Sold on", (r) => r.date], ["Stock", (r) => r.symbol], ["Shares matched", (r) => r.m.quantity], ["Rule", (r) => r.m.rule],
    ["Bought on", (r) => r.m.boughtOn], ["Cost GBP", (r) => r.m.cost.toFixed(2)],
    // The sale's own figures appear once, so a column can be added up.
    ["Sale proceeds GBP", (r) => r.first && r.proceeds.toFixed(2)], ["Selling commission GBP", (r) => r.first && r.fee.toFixed(2)],
    ["Gain GBP", (r) => r.first && r.gain.toFixed(2)],
  ].map(([title, get]) => [title, (r) => get(r) || null])));
}

// What this account's sales would mean for UK Capital Gains Tax if the trades were real.
export default function TaxPanel({ refreshKey }) {
  const [year, setYear] = useState(null); // null: the current tax year
  const [report, setReport] = useState(null);
  const [failed, setFailed] = useState(false);
  const [asked, setAsked] = useState(0);

  useEffect(() => {
    let live = true;
    getTaxReport(year)
      .then((r) => live && (setReport(r), setFailed(false)))
      .catch(() => live && setFailed(true));
    return () => {
      live = false;
    };
  }, [refreshKey, year, asked]);

  return (
    <section className="bg-panel rounded-[28px] p-5 sm:p-6" aria-labelledby="tax-heading">
      <div className="flex flex-wrap items-center justify-between gap-3 mb-4">
        <h2 id="tax-heading" className="text-lg font-bold">UK capital gains</h2>
        {report?.years.length > 1
          ? <div className="max-w-full overflow-x-auto no-scrollbar"><Segmented label="Tax year" options={report.years.map((y) => ({ key: y, label: yearName(y) }))} value={year ?? report.years[0]} onChange={setYear} /></div>
          : report && <span className="text-[13px] text-muted">Tax year {yearName(report.year)}</span>}
      </div>

      {failed && (
        <div role="alert" className="text-sm text-muted">
          The report couldn't be worked out just now.{" "}
          <button type="button" onClick={() => (setFailed(false), setAsked((n) => n + 1))} className="font-medium text-accent hover:underline">Try again</button>
        </div>
      )}
      {!failed && !report && <Skeleton className="h-28 w-full" />}
      {!failed && report && (
        <>
          {report.sales.length === 0
            ? <p className="text-sm text-muted">Nothing sold in this tax year, so there is no gain to report. Holding a stock that has gone up isn't taxed; selling it is.</p>
            : <Allowance report={report} />}

          {report.buyBacks.length > 0 && (
            <div className="flex gap-3 mt-5 rounded-2xl bg-panel-2 p-4">
              <Icon name="info" size={17} className="text-accent shrink-0 mt-0.5" />
              <div className="text-[13px] text-muted space-y-1.5">
                <h3 className="text-sm font-semibold text-bone">The 30-day rule</h3>
                {report.buyBacks.map((b) => (
                  <p key={`${b.symbol}${b.soldOn}`}>
                    Buying {b.symbol} again by {day(b.until, true)} changes the gain on the {b.quantity} you sold on {day(b.soldOn)}: as many as you buy back are matched with the new shares, not your average cost.
                  </p>
                ))}
              </div>
            </div>
          )}

          {report.sales.length > 0 && (
            <>
              <div className="flex items-baseline justify-between gap-3 mt-5 mb-2">
                <h3 className="text-sm font-semibold">Sales</h3>
                <p className="text-xs text-muted">
                  {pounds(report.gains)} gained, {pounds(report.losses)} lost
                </p>
              </div>
              <ul className="space-y-1">
                {report.sales.map((s) => <Sale key={`${s.symbol}${s.date}`} sale={s} />)}
              </ul>
              <button type="button" onClick={() => exportSales(report)} className="mt-3 text-[13px] font-medium text-accent hover:underline inline-flex items-center gap-1.5">
                <Icon name="download" size={14} />
                Download the working
              </button>
            </>
          )}

          <p className="text-xs text-muted mt-5 pt-4 border-t border-line">
            An estimate for practice trades, not tax advice. It assumes you live in the UK and hold these outside an ISA. US funds such as SPY are often taxed as income instead.
            {report.estimatedRates > 0 && ` ${report.estimatedRates} ${report.estimatedRates === 1 ? "trade has" : "trades have"} no exchange rate saved, so today's is used.`}{" "}
            <a href="https://www.gov.uk/tax-sell-shares" target="_blank" rel="noreferrer" className="text-accent underline">How tax on shares works (GOV.UK)</a>
          </p>
        </>
      )}
    </section>
  );
}
