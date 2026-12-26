import { useEffect, useId, useState } from "react";
import { formatWhen } from "../lib/marketStatus";
import { useMarketStatus } from "../lib/useMarketStatus";
import { getTickers, getPrices, placeOrder, getWallets, getFxRates, getExecutionCost } from "../lib/api";
import { formatMoney } from "../lib/formatMoney";
import { showToast } from "../lib/toast";
import PickerRow, { StockChoice, WalletChoice } from "./PickerRow";

const KINDS = [
  { key: "MARKET", label: "Market" },
  { key: "LIMIT", label: "Limit" },
  { key: "STOP_LOSS", label: "Stop-loss" },
  { key: "TRAILING_STOP", label: "Trailing" },
];

// Sell-only on the backend.
const SELL_ONLY = new Set(["STOP_LOSS", "TRAILING_STOP"]);

const KIND_WORDS = { LIMIT: "Limit order", STOP_LOSS: "Stop-loss order", TRAILING_STOP: "Trailing stop" };

const COMMISSION_RATE = 0.0025;
const MINIMUM_FEE = 1;
const FX_SPREAD = 0.005; // same markup the backend applies to every conversion

const KIND_PRICE_WORDS = { LIMIT: "Limit price", STOP_LOSS: "Stop price", TRAILING_STOP: "Stop starts at" };
function SummaryRow({ term, value, strong = false }) {
  return (
    <div className="flex justify-between py-2">
      <dt className="text-muted">{term}</dt>
      <dd className={`font-mono ${strong ? "font-semibold text-bone" : "text-muted"}`}>{value}</dd>
    </div>
  );
}

function ExitPrice({ id, label, value, onChange, suggestion, help }) {
  return (
    <div className="min-w-0">
      <label htmlFor={id} className="text-[13px] text-muted block mb-1.5">{label}</label>
      <input
        id={id}
        type="number"
        min="0.01"
        step="0.01"
        inputMode="decimal"
        value={value}
        onChange={(e) => onChange(e.target.value)}
        placeholder={suggestion ? suggestion.toFixed(2) : "0.00"}
        aria-describedby={help}
        className="w-full bg-panel-2 border border-control rounded-2xl px-4 py-3 text-sm font-mono outline-none focus:border-accent transition-colors"
      />
    </div>
  );
}

// `bare` drops the card and heading, for use inside a sheet that has its own title.
export default function TradePanel({ onOrderPlaced, prefill, refreshKey, bare = false }) {
  const uid = useId();
  const market = useMarketStatus();
  const [tickers, setTickers] = useState([]);
  const [symbol, setSymbol] = useState("");
  const [type, setType] = useState("BUY");
  const [kind, setKind] = useState("MARKET");
  const [quantity, setQuantity] = useState("1");
  const [limitPrice, setLimitPrice] = useState("");
  const [stopPrice, setStopPrice] = useState("");
  const [trailPercent, setTrailPercent] = useState("5");
  const [withExits, setWithExits] = useState(false);
  const [takeProfit, setTakeProfit] = useState("");
  const [stopLoss, setStopLoss] = useState("");
  const [lastPrice, setLastPrice] = useState(null);
  const [submitting, setSubmitting] = useState(false);
  const [wallets, setWallets] = useState([]);
  const [fxRates, setFxRates] = useState([]);
  const [currency, setCurrency] = useState("USD");

  useEffect(() => {
    getTickers().then((data) => {
      setTickers(data);
      // Only a default: a stock picked meanwhile (a prefill that arrived first) is kept.
      if (data.length > 0) setSymbol((current) => current || data[0].symbol);
    });
  }, []);

  // Wallet balances (for the "Pay with" picker) and FX rates (for the
  // estimate). Refreshed after every order so balances stay current.
  useEffect(() => {
    getWallets().then(setWallets).catch(() => {});
    getFxRates().then(setFxRates).catch(() => {});
  }, [refreshKey]);

  useEffect(() => {
    if (!prefill) return;
    if (prefill.symbol) setSymbol(prefill.symbol);
    if (prefill.type) setType(prefill.type);
    if (prefill.quantity) {
      setKind("MARKET");
      setQuantity(String(prefill.quantity));
    }
  }, [prefill]);

  // Stop-loss and trailing stops are sell-only on the backend — switching to BUY while one is
  // selected would otherwise fail on submit with a confusing error.
  useEffect(() => {
    if (type === "BUY" && SELL_ONLY.has(kind)) setKind("MARKET");
  }, [type, kind]);

  useEffect(() => {
    if (!symbol) return;
    getPrices(symbol, { limit: 1 })
      .then((data) => setLastPrice(data[0]?.price ?? null))
      .catch(() => setLastPrice(null));
  }, [symbol]);

  // Stocks only trade in the exchange session. A market order placed while it is closed is queued
  // and fills at the first price after the open; limit and stop orders wait for the open too.
  const selectedTicker = tickers.find((t) => t.symbol === symbol);
  const symbolType = selectedTicker?.assetType;
  const walletOptions = wallets.length ? wallets : [{ currency: "USD", balance: 0 }];
  const selectedWallet = wallets.find((w) => w.currency === currency);
  const marketClosed = symbolType === "STOCK" && market?.stocks && !market.stocks.open;
  const queued = marketClosed && kind === "MARKET";
  const opensWhen = marketClosed ? formatWhen(market.stocks.nextOpen) : "";

  // Where a trailing stop starts: the given percentage below the last price.
  const trailStart = lastPrice && Number(trailPercent) > 0 ? lastPrice * (1 - Number(trailPercent) / 100) : null;
  const referencePrice =
    kind === "LIMIT" ? Number(limitPrice) || lastPrice
    : kind === "STOP_LOSS" ? Number(stopPrice) || lastPrice
    : kind === "TRAILING_STOP" ? trailStart ?? lastPrice
    : lastPrice;
  // A buy can carry both exits; a limit or stop-loss sell can add the one it isn't.
  const asksTakeProfit = type === "BUY" || kind === "STOP_LOSS";
  const asksStopLoss = type === "BUY" || kind === "LIMIT";
  const canHaveExits = type === "BUY" || kind === "LIMIT" || kind === "STOP_LOSS";
  const exits =
    withExits && canHaveExits
      ? {
          ...(asksTakeProfit && Number(takeProfit) > 0 && { takeProfitPrice: Number(takeProfit) }),
          ...(asksStopLoss && Number(stopLoss) > 0 && { stopLossPrice: Number(stopLoss) }),
        }
      : {};
  const hasExits = Object.keys(exits).length > 0;
  // What the market will charge this order on top of the price: half the spread it crosses, plus the
  // impact of its own size. A limit order rests in the book instead, so it pays neither.
  const [execution, setExecution] = useState(null);
  const paysTheSpread = kind !== "LIMIT";
  useEffect(() => {
    const size = Number(quantity);
    if (!symbol || !paysTheSpread || !(size > 0)) {
      setExecution(null);
      return undefined;
    }
    let current = true;
    const timer = setTimeout(() => {
      getExecutionCost(symbol, type, size)
        .then((estimate) => current && setExecution(estimate))
        .catch(() => current && setExecution(null));
    }, 250);
    return () => {
      current = false;
      clearTimeout(timer);
    };
  }, [symbol, type, quantity, paysTheSpread]);

  const notional = referencePrice && quantity ? referencePrice * Number(quantity) : null;
  const estimatedFee = notional ? Math.max(notional * COMMISSION_RATE, MINIMUM_FEE) : null;

  // Every order type can settle in any wallet. A limit buy holds its money
  // (in that wallet's currency) until it fills or is cancelled.
  const settleCurrency = currency;
  const reservesMoney = kind === "LIMIT" && type === "BUY";
  const usdPerUnit =
    settleCurrency === "USD"
      ? 1
      : fxRates.find((r) => r.baseCurrency === settleCurrency && r.quoteCurrency === "USD")?.rate;
  // What leaves (buy) or arrives (sell) in the chosen wallet, incl. the spread.
  const spreadFactor = settleCurrency === "USD" ? 1 : 1 - FX_SPREAD;
  const settlementEstimate =
    notional && estimatedFee && usdPerUnit
      ? type === "BUY"
        ? (notional + estimatedFee) / (usdPerUnit * spreadFactor)
        : ((notional - estimatedFee) * spreadFactor) / usdPerUnit
      : null;

  async function handleSubmit(e) {
    e.preventDefault();
    setSubmitting(true);
    try {
      const order = await placeOrder(
        symbol,
        type,
        Number(quantity),
        kind,
        kind === "LIMIT" ? Number(limitPrice) : null,
        kind === "STOP_LOSS" ? Number(stopPrice) : null,
        settleCurrency === "USD" ? null : settleCurrency,
        kind === "TRAILING_STOP" ? Number(trailPercent) : null,
        ...(hasExits ? [exits] : [])
      );
      const exitWords = !hasExits ? "" : type === "SELL" ? `, with a linked ${kind === "LIMIT" ? "stop-loss" : "take-profit"}` : order.status === "PENDING" ? ", exits follow when it fills" : ", exits in place";
      if (order.status === "PENDING") {
        showToast(
          "success",
          `${order.kind === "MARKET" ? "Market order queued for the open" : `${KIND_WORDS[kind]} placed`}: ${type === "BUY" ? "buy" : "sell"} ${order.quantity} ${order.symbol}` +
            (order.kind === "TRAILING_STOP" ? ` (stop now $${order.stopPrice.toFixed(2)})` : "") +
            (order.settlementCurrency ? ` (${order.type === "BUY" ? "from" : "into"} your ${order.settlementCurrency} wallet)` : "") +
            exitWords
        );
      } else {
        showToast(
          "success",
          `${order.type === "BUY" ? "Bought" : "Sold"} ${order.quantity} ${order.symbol} @ $${order.price.toFixed(2)}` +
            (order.settlementCurrency
              ? ` (${order.type === "BUY" ? "paid" : "received"} ${formatMoney(order.settlementAmount, order.settlementCurrency)})`
              : "") +
            exitWords
        );
      }
      if (hasExits) {
        setWithExits(false);
        setTakeProfit("");
        setStopLoss("");
      }
      onOrderPlaced();
    } catch (err) {
      showToast("error", err.message);
    } finally {
      setSubmitting(false);
    }
  }

  const Wrapper = bare ? "div" : "section";
  return (
    <Wrapper className={bare ? "" : "bg-panel rounded-[28px] p-6"} aria-labelledby={bare ? undefined : `${uid}-title`}>
      {!bare && <h2 id={`${uid}-title`} className="text-lg font-bold mb-4">Trade</h2>}

      <div role="group" aria-label="Order side" className="relative bg-panel-2 rounded-full p-1 mb-3 grid grid-cols-2">
        <div
          className={`absolute top-1 bottom-1 w-[calc(50%-4px)] rounded-full transition-transform duration-200 ${
            type === "BUY" ? "bg-primary translate-x-0" : "bg-loss translate-x-[calc(100%+8px)]"
          }`}
        />
        <button
          type="button"
          aria-pressed={type === "BUY"}
          onClick={() => setType("BUY")}
          className={`relative z-10 py-2 rounded-full text-sm font-medium transition-colors ${
            type === "BUY" ? "text-on-primary" : "text-muted"
          }`}
        >
          Buy
        </button>
        <button
          type="button"
          aria-pressed={type === "SELL"}
          onClick={() => setType("SELL")}
          className={`relative z-10 py-2 rounded-full text-sm font-medium transition-colors ${
            type === "SELL" ? "text-on-loss" : "text-muted"
          }`}
        >
          Sell
        </button>
      </div>

      <div role="group" aria-label="Order type" className="flex gap-1.5 mb-4 text-[13px]">
        {KINDS.map((k) => {
          const disabled = SELL_ONLY.has(k.key) && type === "BUY";
          return (
            <button
              key={k.key}
              type="button"
              disabled={disabled}
              aria-pressed={kind === k.key}
              onClick={() => setKind(k.key)}
              title={disabled ? "Sell orders only" : undefined}
              className={`flex-1 min-w-0 h-8 px-1 whitespace-nowrap rounded-full font-semibold transition-colors disabled:opacity-50 disabled:cursor-not-allowed ${
                kind === k.key ? "bg-bone text-ink" : "bg-panel-2 text-muted hover:text-bone"
              }`}
            >
              {k.label}
            </button>
          );
        })}
      </div>

      <form onSubmit={handleSubmit} className="space-y-3">
        <PickerRow
          id={`${uid}-symbol`}
          label="Symbol"
          value={symbol}
          onChange={setSymbol}
          options={tickers.map((t) => ({ value: t.symbol, text: `${t.symbol} — ${t.name}` }))}
        >
          <StockChoice ticker={selectedTicker} symbol={symbol} price={lastPrice != null && <div className="font-mono text-[15px] font-semibold">{formatMoney(lastPrice)}</div>} />
        </PickerRow>

        <div className="text-center py-3">
          <label htmlFor={`${uid}-quantity`} className="text-[13px] text-muted block">Quantity</label>
          <input
            id={`${uid}-quantity`}
            type="number"
            min="0.0001"
            step="0.0001"
            inputMode="decimal"
            value={quantity}
            onChange={(e) => setQuantity(e.target.value)}
            aria-describedby={`${uid}-worth`}
            className="no-spin w-full bg-transparent text-center text-[44px] leading-tight font-semibold font-mono tracking-tight outline-none rounded-2xl focus-visible:ring-2 focus-visible:ring-accent"
          />
          <div id={`${uid}-worth`} className="text-[15px] text-muted font-mono">
            {notional != null ? `≈ ${formatMoney(notional)}` : "\u00a0"}
          </div>
        </div>

        <PickerRow
          id={`${uid}-currency`}
          label={type === "BUY" ? "Pay with" : "Receive in"}
          value={currency}
          onChange={setCurrency}
          options={walletOptions.map((w) => ({
            value: w.currency,
            text: `${w.currency} — ${formatMoney(w.available ?? w.balance, w.currency)}${type === "BUY" ? " available" : ""}`,
          }))}
        >
          <WalletChoice
            currency={currency}
            caption={type === "BUY" ? "Pay with" : "Receive in"}
            amount={selectedWallet && formatMoney(selectedWallet.available ?? selectedWallet.balance, currency)}
          />
        </PickerRow>

        {kind === "LIMIT" && (
          <div>
            <label htmlFor={`${uid}-limit`} className="text-[13px] text-muted block mb-1.5">Limit price</label>
            <input
              id={`${uid}-limit`}
              type="number"
              min="0.01"
              step="0.01"
              value={limitPrice}
              onChange={(e) => setLimitPrice(e.target.value)}
              placeholder={lastPrice ? lastPrice.toFixed(2) : "0.00"}
              className="w-full bg-panel-2 border border-control rounded-2xl px-4 py-3 text-sm font-mono outline-none focus:border-accent transition-colors"
            />
          </div>
        )}

        {kind === "STOP_LOSS" && (
          <div>
            <label htmlFor={`${uid}-stop`} className="text-[13px] text-muted block mb-1.5">Stop price</label>
            <input
              id={`${uid}-stop`}
              type="number"
              min="0.01"
              step="0.01"
              value={stopPrice}
              onChange={(e) => setStopPrice(e.target.value)}
              placeholder={lastPrice ? lastPrice.toFixed(2) : "0.00"}
              className="w-full bg-panel-2 border border-control rounded-2xl px-4 py-3 text-sm font-mono outline-none focus:border-accent transition-colors"
            />
          </div>
        )}

        {kind === "TRAILING_STOP" && (
          <div>
            <label htmlFor={`${uid}-trail`} className="text-[13px] text-muted block mb-1.5">Trail (%)</label>
            <input
              id={`${uid}-trail`}
              type="number"
              min="0.5"
              max="50"
              step="0.5"
              value={trailPercent}
              onChange={(e) => setTrailPercent(e.target.value)}
              aria-describedby={`${uid}-trail-help`}
              className="w-full bg-panel-2 border border-control rounded-2xl px-4 py-3 text-sm font-mono outline-none focus:border-accent transition-colors"
            />
            <p id={`${uid}-trail-help`} className="text-xs text-dim mt-1.5">
              {trailStart
                ? `Sells if the price falls ${trailPercent}% from its highest point. The stop starts at ${formatMoney(trailStart)} and rises as the price does.`
                : "Sells if the price falls this far from its highest point."}
            </p>
          </div>
        )}

        {canHaveExits && (
          <div className="rounded-2xl border border-line px-4 py-3">
            <label className="flex items-center gap-3 text-sm font-medium cursor-pointer">
              <input type="checkbox" checked={withExits} onChange={(e) => setWithExits(e.target.checked)} className="w-4 h-4 accent-primary" />
              {type === "BUY" ? "Set a take-profit or stop-loss" : kind === "LIMIT" ? "Also sell if the price falls" : "Also sell if the price rises"}
            </label>
            {withExits && (
              <>
                <div className={`grid gap-3 mt-3 ${asksTakeProfit && asksStopLoss ? "grid-cols-2" : ""}`}>
                  {asksTakeProfit && (
                    <ExitPrice id={`${uid}-tp`} label="Take-profit at" value={takeProfit} onChange={setTakeProfit} suggestion={referencePrice && referencePrice * 1.1} help={`${uid}-exits-help`} />
                  )}
                  {asksStopLoss && (
                    <ExitPrice id={`${uid}-sl`} label="Stop-loss at" value={stopLoss} onChange={setStopLoss} suggestion={referencePrice && referencePrice * 0.95} help={`${uid}-exits-help`} />
                  )}
                </div>
                <p id={`${uid}-exits-help`} className="text-xs text-dim mt-2">
                  {type === "BUY" ? "Placed as sell orders once you own the shares. Fill in one or both. " : ""}
                  With both, whichever fills first cancels the other.
                </p>
              </>
            )}
          </div>
        )}

        {marketClosed && (
          <div role="status" className="text-xs text-bone bg-panel-2 rounded-2xl px-3.5 py-3 flex gap-2">
            <span className="w-2 h-2 rounded-full shrink-0 mt-1" style={{ background: "var(--c-s2)" }} aria-hidden="true" />
            <span>
              The market is closed (opens {opensWhen}).{" "}
              {kind === "MARKET"
                ? "Your order is queued and fills at the first price after the open. A buy holds up to 10% above the last price until then."
                : "Limit and stop orders only fill while the market is open."}
            </span>
          </div>
        )}

        {estimatedFee != null && (
          <dl className="text-[13px] divide-y divide-line border-y border-line">
            <SummaryRow term={kind === "MARKET" ? "Last price" : KIND_PRICE_WORDS[kind]} value={formatMoney(referencePrice)} />
            <SummaryRow term="Est. commission" value={formatMoney(estimatedFee)} />
            {execution != null && execution.totalForOrder > 0 && (
              <SummaryRow
                term={`Est. spread and impact (${execution.totalBps} bps)`}
                value={formatMoney(execution.totalForOrder)}
              />
            )}
            <SummaryRow
              term={type === "BUY" ? "Est. total" : "Est. you get"}
              value={formatMoney(
                type === "BUY"
                  ? notional + estimatedFee + (execution?.totalForOrder ?? 0)
                  : notional - estimatedFee - (execution?.totalForOrder ?? 0),
              )}
              strong
            />
          </dl>
        )}

        {execution != null && execution.totalForOrder > 0 && (
          <details className="text-xs text-dim">
            <summary className="cursor-pointer">
              Fills near <span className="font-mono text-bone">{formatMoney(execution.estimatedFill)}</span>, not{" "}
              <span className="font-mono">{formatMoney(execution.referencePrice)}</span>
            </summary>
            <div className="mt-2 space-y-1">
              <div>
                Spread <span className="font-mono">{formatMoney(execution.spreadCost)}</span> a share, size{" "}
                <span className="font-mono">{formatMoney(execution.impactCost)}</span> a share.
              </div>
              <div>{execution.basis}</div>
              <div>
                Estimated from {execution.daysOfHistory} trading {execution.daysOfHistory === 1 ? "day" : "days"}
                {execution.dayVolume ? ` and a ${execution.dayVolume.toLocaleString()}-share day` : ""}. These are
                estimates from this ticker's own history, not a live quote.
              </div>
            </div>
          </details>
        )}

        {kind === "LIMIT" && (
          <p className="text-xs text-dim">A limit order rests in the book, so it earns the spread instead of paying it.</p>
        )}

        {settleCurrency !== "USD" && settlementEstimate != null && (
          <div className="text-xs text-dim">
            {reservesMoney ? "Reserves" : `Est. you ${type === "BUY" ? "pay" : "receive"}:`}{" "}
            <span className="font-mono text-bone">{formatMoney(settlementEstimate, settleCurrency)}</span>
            <span> · includes the 0.5% conversion spread</span>
            {kind !== "MARKET" && (
              <div className="mt-1">
                {reservesMoney ? "Held until the order fills or you cancel it. " : ""}
                The final amount follows the exchange rate when it fills.
              </div>
            )}
          </div>
        )}

        <button
          type="submit"
          disabled={submitting || !symbol || (withExits && canHaveExits && !hasExits)}
          className={`w-full h-12 rounded-full text-[15px] font-semibold disabled:opacity-50 transition-all active:scale-[0.98] ${
            type === "BUY" ? "bg-primary text-on-primary hover:brightness-110" : "bg-loss text-on-loss hover:brightness-110"
          }`}
        >
          {submitting ? "Placing order..." : `${queued ? "Queue " : ""}${type === "BUY" ? (queued ? "buy" : "Buy") : (queued ? "sell" : "Sell")} ${symbol}`}
        </button>
      </form>
    </Wrapper>
  );
}
