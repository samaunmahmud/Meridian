// @vitest-environment node
import { existsSync, readFileSync } from "node:fs";
import { resolve } from "node:path";
import { describe, expect, it, vi } from "vitest";
import { answer, reset } from "./api";
import { closeOf, isTradingDay, lastTraded, marketStatus, newYorkInstant, previousClose } from "./calendar";
import { createExchange } from "./exchange";
import { priceAt, TICKERS } from "./prices";

const at = (iso) => Date.parse(iso);
const OPEN = at("2026-12-22T17:00:00Z"); // Tuesday noon in New York
const SHUT = at("2026-12-22T03:00:00Z");

/** An exchange whose clock the test moves. */
function exchangeAt(start) {
  const clock = { now: start };
  return { clock, x: createExchange(() => clock.now) };
}
const order = (symbol, type, quantity, more = {}) => ({ symbol, type, quantity, kind: "MARKET", ...more });

describe("the market's calendar", () => {
  it.each(["2026-01-01", "2026-01-19", "2026-02-16", "2026-04-03", "2026-05-25", "2026-06-19", "2026-07-03", "2026-09-07", "2026-11-26", "2026-12-25", "2027-03-26", "2026-12-26"])(
    "is shut on %s", (date) => expect(isTradingDay(date)).toBe(false));

  it("closes early around Thanksgiving and Christmas", () => {
    expect([closeOf("2026-11-27"), closeOf("2026-12-24"), closeOf("2026-12-23")]).toEqual([780, 780, 960]);
  });

  it("knows the next open across a weekend and the clocks changing", () => {
    // Clocks went forward on Sunday 8 March 2026: Monday opens an hour earlier in UTC.
    expect(marketStatus(at("2026-03-07T12:00:00Z"))).toEqual({ open: false, nextOpen: "2026-03-09T13:30:00.000Z", nextClose: null });
    expect(marketStatus(OPEN)).toEqual({ open: true, nextOpen: null, nextClose: "2026-12-22T21:00:00.000Z" });
    expect(new Date(newYorkInstant("2026-07-01", 570)).toISOString()).toBe("2026-07-01T13:30:00.000Z");
  });

  it("holds a stock's last price while shut, and measures today from the close before", () => {
    expect(new Date(lastTraded(at("2026-12-26T12:00:00Z"))).toISOString()).toBe("2026-12-24T18:00:00.000Z");
    expect(new Date(previousClose(OPEN)).toISOString()).toBe("2026-12-21T21:00:00.000Z");
    expect(priceAt("NVDA", at("2026-12-25T12:00:00Z"))).toBe(priceAt("NVDA", at("2026-12-26T20:00:00Z")));
  });
});

it("makes prices that are always positive and move like prices", () => {
  for (const { symbol } of TICKERS) {
    const closes = Array.from({ length: 250 }, (_, i) => priceAt(symbol, OPEN - i * 24 * 3600 * 1000));
    expect(Math.min(...closes)).toBeGreaterThan(0);
    const biggest = Math.max(...closes.slice(1).map((p, i) => Math.abs(p / closes[i] - 1)));
    expect(biggest, symbol).toBeLessThan(0.2);
    expect(biggest, symbol).toBeGreaterThan(0.002);
  }
});

describe("trading", () => {
  /** Dollars in must equal dollars held, invested and spent, whatever was done. */
  function balances(x) {
    const { cashBalance, holdings } = x.portfolio();
    const ledger = x.transactions().filter((t) => t.currency === "USD").reduce((sum, t) => sum + t.amount, 10000);
    expect(cashBalance).toBeCloseTo(ledger, 1);
    const bought = new Map();
    for (const o of x.orders().filter((o) => o.status === "FILLED")) bought.set(o.symbol, (bought.get(o.symbol) ?? 0) + (o.type === "BUY" ? 1 : -1) * o.quantity);
    for (const h of holdings) expect(h.quantity).toBeCloseTo(bought.get(h.symbol), 6);
  }

  it("can be opened on any day for years to come", () => {
    for (let day = 0; day < 365 * 5; day += 11) {
      const { x } = exchangeAt(OPEN + day * 24 * 3600 * 1000);
      expect(x.portfolio().cashBalance).toBeGreaterThan(500);
      balances(x);
    }
  });

  it("fills a market order straight away while open, above the screen price by what execution costs", () => {
    const { x } = exchangeAt(OPEN);
    const before = x.portfolio().cashBalance;
    const filled = x.place(order("KO", "BUY", 3));
    expect(filled).toMatchObject({ status: "FILLED", referencePrice: priceAt("KO", OPEN), feeAmount: 1 });
    // A buy crosses the spread and moves the market by its own size, so it never fills at the screen price.
    expect(filled.price).toBeGreaterThan(filled.referencePrice);
    expect(filled.price).toBeCloseTo(filled.referencePrice + filled.spreadCost + filled.impactCost, 4);
    // The fill price carries four decimals; the cash balance is kept in cents.
    expect(x.portfolio().cashBalance).toBeCloseTo(before - 3 * filled.price - 1, 1);
    balances(x);
  });

  it("holds a stock order until the open, but trades crypto at any hour", () => {
    const { clock, x } = exchangeAt(SHUT);
    const heard = [];
    x.subscribe((m) => heard.push(m.kind));
    expect(x.place(order("KO", "BUY", 3)).status).toBe("PENDING");
    expect(x.portfolio().reservedCash).toBeGreaterThan(3 * priceAt("KO", SHUT));
    expect(x.place(order("ETH", "BUY", 0.1)).status).toBe("FILLED");
    x.tick();
    expect(heard).not.toContain("ORDER_FILLED");
    clock.now = OPEN;
    x.tick();
    expect(heard).toContain("ORDER_FILLED");
    expect(x.portfolio().reservedCash).toBe(0);
    balances(x);
  });

  it("refuses what the account can't cover", () => {
    const { x } = exchangeAt(OPEN);
    expect(() => x.place(order("BTC", "BUY", 5))).toThrow(/Not enough USD/);
    expect(() => x.place(order("KO", "SELL", 1))).toThrow(/free to sell/);
    expect(() => x.place(order("NVDA", "BUY", 0))).toThrow(/greater than zero/);
    balances(x);
  });

  it("refuses a sale too small to cover its commission, but still lets the holding be closed", () => {
    const { x } = exchangeAt(OPEN);
    // Commission has a $1 floor. A sliver of bitcoin worth less than that would take money off the balance on a
    // sale, so the server refuses it and so does the demo.
    const before = x.portfolio().holdings.find((h) => h.symbol === "BTC").quantity;
    expect(() => x.place(order("BTC", "SELL", 0.00001))).toThrow(/cost you more than it pays/);
    expect(x.portfolio().holdings.find((h) => h.symbol === "BTC").quantity).toBe(before);

    // A whole holding worth less than the commission can still be sold, or it could never be got rid of. The cash
    // goes down, and that is the seller's choice rather than a surprise.
    const cashBefore = x.portfolio().cashBalance;
    x.place(order("KO", "BUY", 0.001));
    const owned = x.portfolio().holdings.find((h) => h.symbol === "KO").quantity;
    expect(owned).toBeCloseTo(0.001, 9);
    x.place(order("KO", "SELL", 0.001));
    expect(x.portfolio().holdings.find((h) => h.symbol === "KO")).toBeUndefined();
    // Two $1 commissions, and the shares bought back at about what they sold for.
    expect(x.portfolio().cashBalance).toBeLessThan(cashBefore - 1.9);
  });

  it("won't sell shares that an open order already holds", () => {
    const { x } = exchangeAt(OPEN);
    const { quantity, availableQuantity } = x.portfolio().holdings.find((h) => h.symbol === "NVDA");
    // A take-profit and a stop-loss on the same half, held once.
    const [take] = x.orders().filter((o) => o.status === "PENDING");
    expect(availableQuantity).toBeCloseTo(quantity - take.quantity, 6);
    expect(() => x.place(order("NVDA", "SELL", quantity))).toThrow(/free to sell/);
  });

  it("cancels one half of a pair when the other fills", () => {
    const { clock, x } = exchangeAt(OPEN);
    const price = priceAt("KO", OPEN);
    x.place(order("KO", "BUY", 4, { takeProfitPrice: price + 0.01, stopLossPrice: price * 0.5 }));
    const pair = () => x.orders().filter((o) => o.symbol === "KO" && o.type === "SELL");
    expect(pair().map((o) => o.status)).toEqual(["PENDING", "PENDING"]);
    // Look forward to a trading moment when the price is above the take-profit.
    while (!(marketStatus(clock.now).open && priceAt("KO", clock.now) > price + 0.01)) clock.now += 3600_000;
    x.tick();
    expect(pair().map((o) => o.status).sort()).toEqual(["CANCELLED", "FILLED"]);
    balances(x);
  });

  it("moves an exit without letting go of its partner", () => {
    const { x } = exchangeAt(OPEN);
    const [stop, take] = x.orders().filter((o) => o.status === "PENDING").sort((a, b) => b.id - a.id);
    const moved = x.replace(stop.id, { quantity: stop.quantity, stopPrice: stop.stopPrice - 1 });
    expect(moved.linkedOrderId).toBe(take.id);
    expect(x.orders().find((o) => o.id === take.id)).toMatchObject({ status: "PENDING", linkedOrderId: moved.id });
  });

  it("doesn't call money added or converted a gain", () => {
    const { x } = exchangeAt(OPEN);
    const growth = () => x.history("ALL").at(-1).growth;
    const before = growth();
    x.deposit("USD", 5000);
    x.convert({ fromCurrency: "USD", toCurrency: "GBP", amount: 1000 });
    expect(growth()).toBeCloseTo(before, 6);
    expect(x.portfolio().amountPutIn).toBe(14000);
    expect(x.wallets().find((w) => w.currency === "GBP").balance).toBeCloseTo((1000 / 1.34) * 0.995, 1);
    x.place(order("KO", "BUY", 5, { settlementCurrency: "GBP" }));
    expect(growth()).toBeCloseTo(before, 4);
    balances(x);
  });

  it("fires an alert once", () => {
    const { x } = exchangeAt(OPEN);
    const heard = [];
    x.subscribe((m) => m.kind === "ALERT_TRIGGERED" && heard.push(m));
    x.addAlert({ symbol: "ETH", direction: "BELOW", targetPrice: 1e6 });
    x.tick();
    x.tick();
    expect(heard).toHaveLength(1);
  });

  it("agrees with itself from page to page", () => {
    const { x } = exchangeAt(OPEN);
    const { totalValue, holdings } = x.portfolio();
    expect(x.history("ALL").at(-1).value).toBeCloseTo(totalValue, 0);
    expect(x.performance().unrealizedPnL).toBeCloseTo(holdings.reduce((s, h) => s + h.gainLoss, 0), 1);
    // Profit on trades less commission is exactly how far the total is from the money put in.
    const { totalPnL, feesPaid } = x.performance();
    expect(10000 + totalPnL - feesPaid).toBeCloseTo(totalValue, 0);
    expect(x.risk("ALL", "SPY").dailyReturns).toBeGreaterThan(60);
    // The worst 2.5% of days, from the same returns: the average of them is at least as deep as where they start, and
    // the demo's made-up prices have a fatter tail than a bell curve fitted to them, as real prices do.
    const { tail } = x.risk("ALL", "SPY");
    expect(tail.observed.expectedShortfall).toBeGreaterThanOrEqual(tail.observed.valueAtRisk);
    expect(tail.observed.expectedShortfall).toBeGreaterThan(tail.normal.expectedShortfall);
    expect(tail.tenDayShortfall).toBeCloseTo(tail.observed.expectedShortfall * Math.sqrt(10), 1);
    // Eighty-odd days is not enough to test the figure against days it has not seen, and the demo does not pretend.
    expect(tail.backtest).toBeNull();
    expect(x.benchmark("SPY", "ALL").portfolioReturn).toBeCloseTo((x.history("ALL").at(-1).growth - 1) * 100, 1);
  });
});

// The demo stands in for the server, so its answers must have the fields the server's Java records have.
const DTO = resolve(process.cwd(), "../meridian-backend/src/main/java/com/meridian/backend/dto");
describe.skipIf(!existsSync(DTO))("the demo's answers match the server's", () => {
  function fields(record) {
    const [file, inner] = record.split(".");
    const source = readFileSync(resolve(DTO, `${file}.java`), "utf8").replace(/\/\*[\s\S]*?\*\/|\/\/.*/g, "");
    const list = new RegExp(`record ${inner ?? file}\\(([^)]*)\\)`).exec(source)[1].replace(/<[^>]*>/g, "");
    return list.split(",").map((f) => f.trim().split(/\s+/).at(-1)).sort();
  }

  it.each([
    ["/portfolio", "PortfolioResponse"], ["/portfolio", "HoldingResponse", (r) => r.holdings[0]], ["/portfolio/history", "PortfolioSnapshotResponse", (r) => r[0]],
    ["/orders", "OrderResponse", (r) => r[0]], ["/portfolio/transactions", "TransactionResponse", (r) => r[0]], ["/portfolio/books", "BooksCheckResponse"],
    ["/portfolio/tax", "TaxReportResponse"], ["/portfolio/tax", "TaxReportResponse.Sale", (r) => r.sales[0]], ["/portfolio/tax", "TaxReportResponse.Match", (r) => r.sales[0].matches[0]], ["/portfolio/tax", "TaxReportResponse.BuyBack", (r) => r.buyBacks[0]],
    ["/wallets", "WalletResponse", (r) => r[0]],
    ["/fx-rates", "FxRateResponse", (r) => r[0]], ["/alerts", "AlertResponse", (r) => r[0]], ["/watchlist", "WatchlistItemResponse", (r) => r[0]],
    ["/market/changes", "MoverResponse", (r) => r[0]], ["/market/movers", "MoversResponse"], ["/tickers", "TickerResponse", (r) => r[0]],
    ["/prices/NVDA?range=1M", "PricePointResponse", (r) => r[0]], ["/dividends/KO", "DividendInfoResponse"], ["/auth/me", "AuthResponse"],
    ["/portfolio/performance", "PerformanceResponse"], ["/portfolio/performance", "PerformanceResponse.Trade", (r) => r.bestTrade],
    ["/portfolio/performance", "PerformanceResponse.SymbolPerformance", (r) => r.bySymbol[0]],
    ["/portfolio/benchmark?symbol=SPY&range=1M", "BenchmarkResponse"], ["/portfolio/risk?range=ALL&symbol=SPY", "RiskResponse"],
    ["/portfolio/risk?range=ALL&symbol=SPY", "RiskResponse.Drawdown", (r) => r.drawdown], ["/portfolio/risk?range=ALL&symbol=SPY", "RiskResponse.Check", (r) => r.checks[0]],
    ["/portfolio/risk?range=ALL&symbol=SPY", "RiskResponse.Benchmark", (r) => r.benchmark],
    ["/portfolio/risk?range=ALL&symbol=SPY", "RiskResponse.Tail", (r) => r.tail],
    ["/portfolio/risk?range=ALL&symbol=SPY", "RiskResponse.Estimate", (r) => r.tail.observed],
    ["/portfolio/rebalance", "RebalanceResponse"], ["/portfolio/rebalance", "RebalanceResponse.Row", (r) => r.rows[0]], ["/portfolio/rebalance", "RebalanceResponse.Cash", (r) => r.cash],
    ["/portfolio/mirror", "MirrorResponse"], ["/portfolio/mirror", "MirrorResponse.Disposition", (r) => r.disposition],
    ["/portfolio/mirror", "MirrorResponse.HoldTimes", (r) => r.holdTimes],
    ["/portfolio/mirror", "MirrorResponse.WhatHappenedNext", (r) => r.whatHappenedNext],
    ["/portfolio/mirror", "MirrorResponse.Activity", (r) => r.activity],
    ["/portfolio/real-return?symbol=SPY", "RealReturnResponse"],
    ["/portfolio/real-return?symbol=SPY", "RealReturnResponse.Matched", (r) => r.matched],
    ["/portfolio/stops", "StopCheckResponse"], ["/portfolio/stops", "StopCheckResponse.Stop", (r) => r.stops[0]],
  ])("%s as %s", (path, record, pick = (r) => r) => {
    vi.useFakeTimers({ now: OPEN });
    reset();
    expect(Object.keys(pick(answer(path))).sort()).toEqual(fields(record));
    vi.useRealTimers();
  });
});

it("says plainly when the demo leaves something out", () => {
  expect(() => answer("/auth/change-password", { method: "POST", body: "{}" })).toThrow(/Create an account/);
});
