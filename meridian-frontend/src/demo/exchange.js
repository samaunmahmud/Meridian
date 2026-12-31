// The demo's exchange: an account whose orders really fill, against made-up prices, by the server's rules.
// Everything shown is worked out from the orders and transactions below, so the pages can't disagree.
import { newYorkTime } from "../lib/marketDay";
import { addDays, isTradingDay, lastTraded, marketStatus, nextTradingDay, opensAt, closesAt, previousClose } from "./calendar";
import { diversification } from "./diversification";
import { demoEstimate } from "./executionCost";
import { mirror as behaviourMirror } from "./mirror";
import { matched as matchedBenchmark, moneyWeighted } from "./realReturn";
import { judge as judgeStop } from "./stops";
import { replay as replaySettlement, settlementDate, violationsInWindow } from "./settlement";
import { CONSTITUENTS, FUNDS, priceAt, PUBLISHED_ON, TICKERS } from "./prices";
import { lookThrough } from "./lookThrough";
import { labAnswer, patternlessMarket } from "./strategyLab";
import { taxReport } from "./tax";
import { BASEL_TAIL, backtest as tailBacktest, gaussian as tailGaussian, historical as tailHistorical, scaleOverDays } from "./tailRisk";

const DAY = 24 * 60 * 60 * 1000;
const START_CASH = 10000;
const COMMISSION = 0.0025;
const FX_SPREAD = 0.005;
const QUEUED_BUY_CUSHION = 0.1;
const RISK_FREE_PERCENT = 4;
const MIN_DAILY_RETURNS = 20;
// The tail figures need a tail to average: floor(40 * 2.5%) is one day. The backtest needs a 250-day window and
// sixty days after it. Both match the backend (RiskService), so the demo says the same thing the real thing says.
const MIN_TAIL_RETURNS = 40;
const TAIL_WINDOW = 250;
const MIN_BACKTEST_DAYS = 60;
const RANGES = { "1D": 1, "1W": 7, "1M": 30, "3M": 90, "1Y": 365 };
export const USD_PER = { USD: 1, EUR: 1.17, GBP: 1.34 };

const round = (n, places = 2) => Math.round((n + Number.EPSILON) * 10 ** places) / 10 ** places;
const total = (list, of) => list.reduce((sum, x) => sum + of(x), 0);
const isoAt = (ms) => new Date(ms).toISOString();
const money = (n) => `$${n.toFixed(2)}`;
export const commission = (notional) => Math.max(1, round(notional * COMMISSION, 4));

export class Refused extends Error {
  constructor(message, status = 400) {
    super(message);
    this.status = status;
  }
}

// What the account did before you arrived: [days ago, dollars bought or the share of a holding sold, symbol, note].
// In dollars, so it fits the starting cash whatever the prices are by then.
const PAST = [
  [118, 1300, "NVDA", "Buying the leader, in two goes"],
  [111, 1200, "AAPL"],
  [97, 1500, "SPY", "The boring part"],
  [84, 800, "BTC"],
  [70, 900, "TSLA"],
  [55, 700, "NVDA"],
  [41, -1, "TSLA", "Too bumpy for me"],
  [33, 900, "JPM"],
  [19, -0.25, "NVDA", "Taking some off the top"],
  [8, 700, "SPY"],
];

export function createExchange(clock = Date.now) {
  let nextId = 1;
  const id = () => nextId++;
  const orders = [];
  const transactions = []; // oldest first; amounts are signed
  const wallets = { USD: START_CASH, EUR: 0, GBP: 0 };
  let recurring = [];
  let alerts = [];
  let targets = [];
  const notes = new Map();
  const listeners = new Set();
  const tell = (message) => listeners.forEach((listener) => listener(message));

  const ticker = (symbol) => {
    const found = TICKERS.find((t) => t.symbol === String(symbol).toUpperCase());
    if (!found) throw new Refused(`${symbol} isn't in the demo`, 404);
    return found;
  };
  const isOpen = (symbol, at = clock()) => ticker(symbol).assetType === "CRYPTO" || marketStatus(at).open;

  function record(type, currency, amount, description, at, relatedOrderId = null) {
    wallets[currency] = round(wallets[currency] + amount, 4);
    transactions.push({ id: id(), type, amount: round(amount, 4), balanceAfter: round(wallets[currency]), currency, description, relatedOrderId, createdAt: isoAt(at) });
  }

  /** Shares and average cost of everything held, at any moment. */
  function positions(at = clock()) {
    const held = new Map();
    for (const o of orders.filter((x) => x.status === "FILLED" && Date.parse(x.executedAt) <= at).sort((a, b) => Date.parse(a.executedAt) - Date.parse(b.executedAt))) {
      const p = held.get(o.symbol) ?? { quantity: 0, avgCost: 0 };
      if (o.type === "BUY") p.avgCost = (p.avgCost * p.quantity + o.price * o.quantity) / (p.quantity + o.quantity);
      p.quantity = round(p.quantity + (o.type === "BUY" ? o.quantity : -o.quantity), 8);
      if (p.quantity > 0) held.set(o.symbol, p);
      else held.delete(o.symbol);
    }
    return held;
  }

  const pending = () => orders.filter((o) => o.status === "PENDING");
  // Half of a take-profit / stop-loss pair doesn't hold the shares twice.
  const heldFor = (symbol, except) => total(pending().filter((o) => o.symbol === symbol && o.type === "SELL" && o !== except && !(o.linkedOrderId && o.linkedOrderId < o.id)), (o) => o.quantity);
  const reserved = (currency) => round(total(pending().filter((o) => (o.settlementCurrency ?? "USD") === currency), (o) => o.held ?? 0));
  const available = (currency) => round(wallets[currency] - reserved(currency));

  /** What a market order of this size actually costs, given the ticker's own trading days. */
  function costOf(symbol, type, quantity, price, at) {
    return demoEstimate(symbol, type, quantity, at, price);
  }

  function fill(order, price, at, cost = null) {
    const currency = order.settlementCurrency ?? "USD";
    const notional = price * order.quantity;
    const fee = commission(notional);
    const buying = order.type === "BUY";
    // Paying from another wallet converts at the rate less the spread, against you either way.
    const rate = currency === "USD" ? 1 : USD_PER[currency] * (buying ? 1 - FX_SPREAD : 1 + FX_SPREAD);
    const held = order.held ?? 0;
    order.held = 0;
    if (buying && (notional + fee) / rate > available(currency) + 0.005) {
      order.held = held;
      throw new Refused(`Not enough ${currency}: this costs ${money(notional + fee)} and ${money(available(currency) * rate)} is available`);
    }
    const owned = positions(at).get(order.symbol);
    if (!buying && (owned?.quantity ?? 0) < order.quantity) throw new Refused(`You have ${owned?.quantity ?? 0} ${order.symbol} to sell`);
    // Commission has a floor, so a small enough sale raises less than it costs and the balance falls on a sale. The
    // server refuses that, and the demo has to refuse it the same way or it teaches the wrong thing. Closing the
    // position outright is the exception, because otherwise a leftover worth less than the commission could never be
    // sold at all — except into another wallet, where a negative amount cannot be credited.
    if (!buying && fee >= notional) {
      if ((owned?.quantity ?? 0) !== order.quantity) {
        throw new Refused(`Selling ${order.quantity} ${order.symbol} raises ${money(notional)} and the commission on it is ${money(fee)}, so the sale would cost you more than it pays. Sell more of it, or sell the whole holding to close it.`);
      }
      if (currency !== "USD") {
        throw new Refused(`This sale is worth less than its commission; sell it into your USD balance instead`);
      }
    }
    Object.assign(order, {
      status: "FILLED", price, feeAmount: fee, executedAt: isoAt(at),
      referencePrice: cost?.referencePrice ?? null,
      spreadCost: cost?.spreadCost ?? null,
      impactCost: cost?.impactCost ?? null,
      realizedPnL: buying ? null : round((price - owned.avgCost) * order.quantity),
      settlementAmount: currency === "USD" ? null : round((buying ? notional + fee : notional - fee) / rate),
    });
    const what = `${buying ? "Bought" : "Sold"} ${order.quantity} ${order.symbol} @ ${money(price)}`;
    record(order.type, currency, (buying ? -notional : notional) / rate, what, at, order.id);
    record("FEE", currency, -fee / rate, `Commission on ${order.symbol}`, at, order.id);
    if (order.linkedOrderId) cancel(orders.find((o) => o.id === order.linkedOrderId));
    if (buying && (order.takeProfitPrice || order.stopLossPrice)) placeExits(order, at);
  }

  function cancel(order) {
    if (order?.status !== "PENDING") return;
    order.status = "CANCELLED";
    order.held = 0;
  }

  function add(fields, at) {
    const order = {
      id: id(), symbol: null, type: null, kind: "MARKET", status: "PENDING", quantity: 0, limitPrice: null, stopPrice: null, price: null, feeAmount: null,
      createdAt: isoAt(at), executedAt: null, realizedPnL: null, rejectionReason: null, settlementCurrency: null, settlementAmount: null, trailPercent: null,
      note: null, linkedOrderId: null, takeProfitPrice: null, stopLossPrice: null,
      referencePrice: null, spreadCost: null, impactCost: null, ...fields,
    };
    orders.push(order);
    return order;
  }

  function placeExits({ symbol, quantity, settlementCurrency, takeProfitPrice, stopLossPrice }, at) {
    const shared = { symbol, quantity, settlementCurrency, type: "SELL" };
    const pair = [
      takeProfitPrice && add({ ...shared, kind: "LIMIT", limitPrice: takeProfitPrice }, at),
      stopLossPrice && add({ ...shared, kind: "STOP_LOSS", stopPrice: stopLossPrice }, at),
    ].filter(Boolean);
    if (pair.length === 2) [pair[0].linkedOrderId, pair[1].linkedOrderId] = [pair[1].id, pair[0].id];
  }

  function place(request, replacing = null) {
    const now = clock();
    const { symbol } = ticker(request.symbol);
    const { type, kind = "MARKET", takeProfitPrice = null, stopLossPrice = null, trailPercent = null, settlementCurrency = null } = request;
    const [quantity, limitPrice, stopPrice] = [Number(request.quantity), request.limitPrice, request.stopPrice].map((n) => (n == null ? null : Number(n)));
    const price = priceAt(symbol, now);
    if (!(quantity > 0)) throw new Refused("Quantity must be greater than zero");
    if (kind === "LIMIT" && !(limitPrice > 0)) throw new Refused("A limit order requires a positive limit price");
    if (kind === "STOP_LOSS" && !(stopPrice > 0)) throw new Refused("A stop-loss order requires a positive stop price");
    if ((kind === "STOP_LOSS" || kind === "TRAILING_STOP") && type === "BUY") throw new Refused("Stop orders are only supported on the sell side");
    if (kind === "TRAILING_STOP" && !(trailPercent >= 0.5 && trailPercent <= 50)) throw new Refused("The trail must be between 0.5% and 50%");
    const reference = limitPrice ?? price;
    if (type === "BUY" && takeProfitPrice && takeProfitPrice <= reference) throw new Refused(`The take-profit must be above ${money(reference)}`);
    if (type === "BUY" && stopLossPrice && stopLossPrice >= reference) throw new Refused(`The stop-loss must be below ${money(reference)}`);
    if (type === "SELL") {
      const free = round((positions().get(symbol)?.quantity ?? 0) - heldFor(symbol, replacing), 8);
      if (free < quantity) throw new Refused(`You have ${Math.max(0, free)} ${symbol} free to sell`);
    }

    const fields = { symbol, type, kind, quantity, limitPrice, stopPrice, settlementCurrency, trailPercent, takeProfitPrice, stopLossPrice };
    if (type === "SELL" && kind !== "MARKET" && (takeProfitPrice || stopLossPrice)) {
      placeExits({ ...fields, takeProfitPrice: takeProfitPrice ?? limitPrice, stopLossPrice: stopLossPrice ?? stopPrice }, now);
      return orders.at(-1);
    }
    if (kind === "MARKET" && isOpen(symbol, now)) {
      const order = add(fields, now);
      try {
        // A market order crosses the spread and moves the market by its own size; both are estimated
        // from this ticker's own days, exactly as the server does it (see executionCost.js).
        const cost = costOf(symbol, type, quantity, price, now);
        fill(order, cost.estimatedFill, now, cost);
      } catch (error) {
        orders.splice(orders.indexOf(order), 1);
        throw error;
      }
      return order;
    }
    if (kind === "TRAILING_STOP") fields.stopPrice = round(price * (1 - trailPercent / 100));
    if (type === "BUY") {
      const notional = quantity * (kind === "LIMIT" ? limitPrice : price * (1 + QUEUED_BUY_CUSHION));
      const currency = settlementCurrency ?? "USD";
      fields.held = round((notional + commission(notional)) / (USD_PER[currency] * (currency === "USD" ? 1 : 1 - FX_SPREAD)));
      if (fields.held > available(currency)) throw new Refused(`Not enough ${currency}: this order would hold ${fields.held.toFixed(2)} and ${available(currency).toFixed(2)} is available`);
    }
    return add(fields, now);
  }

  const isDue = (o, price) =>
    o.kind === "MARKET" || (o.kind === "LIMIT" ? (o.type === "BUY" ? price <= o.limitPrice : price >= o.limitPrice) : price <= o.stopPrice);

  /** One beat: move the prices, fill what is due, fire alerts. */
  function tick() {
    const now = clock();
    for (const { symbol } of TICKERS) {
      if (isOpen(symbol, now)) tell({ kind: "PRICE_UPDATE", symbol, price: priceAt(symbol, now), recordedAt: isoAt(now) });
    }
    for (const order of pending()) {
      // A fill earlier in this beat may have cancelled the other half of its pair.
      if (order.status !== "PENDING" || !isOpen(order.symbol, now)) continue;
      const price = priceAt(order.symbol, now);
      if (order.kind === "TRAILING_STOP") order.stopPrice = Math.max(order.stopPrice, round(price * (1 - order.trailPercent / 100)));
      if (!isDue(order, price)) continue;
      const { id: orderId, symbol, type, quantity } = order;
      try {
        // A limit order rests in the book at its own price, so it pays no spread. A stop, once it
        // triggers, is a market order and pays what one costs.
        const cost = order.kind === "LIMIT" ? null : costOf(symbol, type, quantity, price, now);
        fill(order, cost ? cost.estimatedFill : price, now, cost);
        tell({ kind: "ORDER_FILLED", orderId, symbol, type, quantity, price, executedAt: order.executedAt });
      } catch (error) {
        Object.assign(order, { status: "REJECTED", held: 0, rejectionReason: error.message });
        tell({ kind: "ORDER_REJECTED", orderId, symbol, type, quantity, reason: error.message });
      }
    }
    for (const alert of alerts.filter((a) => !a.triggered)) {
      const price = priceAt(alert.symbol, now);
      if (alert.direction === "ABOVE" ? price < alert.targetPrice : price > alert.targetPrice) continue;
      Object.assign(alert, { triggered: true, triggeredAt: isoAt(now) });
      tell({ kind: "ALERT_TRIGGERED", alertId: alert.id, symbol: alert.symbol, direction: alert.direction, targetPrice: alert.targetPrice, triggeredPrice: price, triggeredAt: alert.triggeredAt });
    }
  }

  /** As the server's BooksCheck. Shares are always worked out from the orders here, so only money can differ. */
  function books() {
    const differences = Object.keys(wallets).map((currency) => ({
      item: `${currency} balance`, recorded: wallets[currency],
      expected: round((currency === "USD" ? START_CASH : 0) + total(transactions.filter((t) => t.currency === currency), (t) => t.amount), 4),
    })).filter((d) => Math.abs(d.recorded - d.expected) > 0.01);
    return { balanced: differences.length === 0, entriesChecked: transactions.length + orders.filter((o) => o.status === "FILLED").length, differences, checkedAt: isoAt(clock()) };
  }

  function tax(year) {
    const filled = orders.filter((o) => o.status === "FILLED").map((o) => ({
      symbol: o.symbol, name: ticker(o.symbol).name, buy: o.type === "BUY", at: Date.parse(o.executedAt), quantity: o.quantity,
      value: (o.price * o.quantity) / USD_PER.GBP, fee: o.feeAmount / USD_PER.GBP,
    }));
    const report = taxReport(filled, clock(), year);
    if (!report) throw new Refused(`There are no trades in ${year}`);
    return report;
  }

  function portfolio() {
    const now = clock();
    const holdings = [...positions()].map(([symbol, { quantity, avgCost }]) => {
      const currentPrice = priceAt(symbol, now);
      const reservedQuantity = heldFor(symbol);
      return {
        symbol, name: ticker(symbol).name, quantity, reservedQuantity, availableQuantity: round(quantity - reservedQuantity, 8), avgCost: round(avgCost, 4), currentPrice,
        marketValue: round(quantity * currentPrice), gainLoss: round(quantity * (currentPrice - avgCost)), gainLossPct: round((currentPrice / avgCost - 1) * 100),
      };
    }).sort((a, b) => b.marketValue - a.marketValue);
    const holdingsValue = round(total(holdings, (h) => h.marketValue));
    return {
      cashBalance: round(wallets.USD), reservedCash: reserved("USD"), availableCash: available("USD"), holdingsValue,
      totalValue: round(wallets.USD + holdingsValue), holdings, amountPutIn: round(START_CASH + total(flows(), (f) => f.amount)),
    };
  }

  /** Dollars moved in or out of what the total counts: not a gain or a loss. */
  function flows() {
    const direct = transactions.filter((t) => t.currency === "USD" && ["DEPOSIT", "WITHDRAWAL", "CONVERSION"].includes(t.type)).map((t) => ({ at: Date.parse(t.createdAt), amount: t.amount }));
    const otherWallet = orders.filter((o) => o.status === "FILLED" && (o.settlementCurrency ?? "USD") !== "USD")
      .map((o) => ({ at: Date.parse(o.executedAt), amount: o.price * o.quantity * (o.type === "BUY" ? 1 : -1) }));
    return [...direct, ...otherWallet].sort((a, b) => a.at - b.at);
  }

  /** The total at each moment, and the time-weighted growth of the money: oldest first. */
  function history(range) {
    const now = clock();
    const began = Date.parse(orders[0].executedAt) - 60000;
    const from = RANGES[range] ? Math.max(began, now - RANGES[range] * DAY) : began;
    const count = 120;
    // Every trading day's close is in, so daily returns are measured close to close.
    const times = Array.from({ length: count }, (_, i) => Math.round(from + ((now - from) * i) / (count - 1)));
    for (let date = newYorkTime(new Date(from)).date; date <= newYorkTime(new Date(now)).date; date = addDays(date, 1)) {
      if (isTradingDay(date) && closesAt(date) > from && closesAt(date) < now) times.push(closesAt(date));
    }
    // Valuing the account at the moment money moves keeps the money itself out of the growth.
    const moved = flows();
    times.push(...moved.map((f) => f.at).filter((at) => at > from));
    let growth = 1;
    let before = null;
    return [...new Set(times)].sort((a, b) => a - b).map((at) => {
      const cash = START_CASH + total(transactions.filter((t) => t.currency === "USD" && Date.parse(t.createdAt) <= at), (t) => t.amount);
      const value = cash + total([...positions(at)], ([symbol, p]) => p.quantity * priceAt(symbol, at));
      const flow = before ? total(moved.filter((f) => f.at > before.at && f.at <= at), (f) => f.amount) : 0;
      if (before) growth *= (value - flow) / before.value;
      before = { at, value };
      return { at, value, growth, putIn: START_CASH + total(moved.filter((f) => f.at <= at), (f) => f.amount) };
    });
  }

  function benchmark(symbol, range) {
    const points = history(range);
    const base = priceAt(ticker(symbol).symbol, points[0].at);
    const percent = (x) => round((x - 1) * 100);
    const rows = points.map((p) => ({ at: isoAt(p.at), portfolio: percent(p.growth), benchmark: percent(priceAt(symbol, p.at) / base) }));
    return { symbol, name: ticker(symbol).name, portfolioReturn: rows.at(-1).portfolio, benchmarkReturn: rows.at(-1).benchmark, points: rows };
  }

  function risk(range, symbol) {
    const points = history(range);
    const today = newYorkTime(new Date(clock())).date;
    const closes = points.map((p) => ({ ...p, date: newYorkTime(new Date(p.at)).date })).filter((p) => p.date < today && isTradingDay(p.date) && p.at === closesAt(p.date));
    const daily = closes.slice(1).map((p, i) => ({ mine: p.growth / closes[i].growth - 1, theirs: symbol ? priceAt(symbol, p.at) / priceAt(symbol, closes[i].at) - 1 : 0 }));
    const enough = daily.length >= MIN_DAILY_RETURNS;
    const mean = (list) => total(list, (x) => x) / list.length;
    const yearly = (list) => Math.sqrt(total(list, (x) => (x - mean(list)) ** 2) / (list.length - 1)) * Math.sqrt(252);
    const [mine, theirs] = [daily.map((d) => d.mine), daily.map((d) => d.theirs)];
    const free = RISK_FREE_PERCENT / 100;
    const downside = Math.sqrt(total(mine, (r) => Math.min(0, r - free / 252) ** 2) / mine.length) * Math.sqrt(252);
    const ratio = (by) => (enough && by > 0 ? round((mean(mine) * 252 - free) / by) : null);
    const covariance = total(daily, (d) => (d.mine - mean(mine)) * (d.theirs - mean(theirs)));

    let peak = points[0];
    let worst = { fall: 0, peak: null, trough: null };
    const falls = points.map((p) => {
      if (p.growth >= peak.growth) peak = p;
      const fall = (p.growth / peak.growth - 1) * 100;
      if (fall < worst.fall) worst = { fall, peak, trough: p };
      return { at: isoAt(p.at), value: round(fall) };
    });
    const recovered = worst.trough && points.find((p) => p.at > worst.trough.at && p.growth >= worst.peak.growth);
    const when = (p) => (p ? isoAt(p.at) : null);

    const tail = tailFigures(mine);

    const { holdings, totalValue, amountPutIn } = portfolio();
    const atMost = (id, value, limit, of = null) => ({
      id, verdict: value <= limit ? "PASSED" : "FAILED", value: round(value), limit, symbol: of, note: null,
    });
    const invested = total(holdings, (h) => h.marketValue);
    const crypto = total(holdings.filter((h) => ticker(h.symbol).assetType === "CRYPTO"), (h) => h.marketValue);

    // Both concentration checks read through the funds held, exactly as the server does. Counting
    // an index fund as one position told the holder that the most diversified thing they owned was
    // their biggest concentration risk, and that their money was spread across fewer companies than
    // it was -- wrong in opposite directions in the same panel. Where a fund's contents are not
    // loaded the answer is a range, and a check whose range straddles its limit says so.
    const look = concentration();
    const largestCompany = () => {
      if (look.exposures.length === 0) {
        const biggest = [...holdings].sort((a, b) => b.marketValue - a.marketValue)[0];
        return { id: "LARGEST_HOLDING", verdict: "UNKNOWN", value: round((biggest.marketValue / totalValue) * 100),
                 limit: 25, symbol: biggest.symbol,
                 note: "Every holding is a fund whose contents are not loaded, so there is nothing to look through." };
      }
      const top = look.exposures[0];
      // The look-through measures shares of the invested money, leaving cash out on purpose. This
      // check has always measured against the whole portfolio and its 25% limit is calibrated to
      // that, so the shares are restated before they meet the limit. Otherwise the change would
      // quietly move the line as well, and fail someone whose only change was holding more cash.
      const whole = (share) => (totalValue > 0 && look.invested > 0 ? round((share * look.invested) / totalValue) : share);
      const floor = whole(top.share);
      const ceiling = round(floor + whole(look.unattributed));
      if (floor > 25) return { id: "LARGEST_HOLDING", verdict: "FAILED", value: floor, limit: 25, symbol: top.symbol, note: null };
      if (ceiling <= 25) return { id: "LARGEST_HOLDING", verdict: "PASSED", value: floor, limit: 25, symbol: top.symbol, note: null };
      return { id: "LARGEST_HOLDING", verdict: "UNKNOWN", value: floor, limit: 25, symbol: top.symbol,
               note: `${whole(look.unattributed)}% of the money is inside funds whose contents are not loaded, so this could be as much as ${ceiling}%.` };
    };
    const spreadCheck = () => {
      // One decimal, as this check has always reported: the second place is meaningless on a
      // figure whose range is often several whole companies wide.
      const worst = round(look.holdsAtLeast, 1);
      const best = round(look.holdsAtMost, 1);
      if (look.positions === 0) return { id: "SPREAD", verdict: "UNKNOWN", value: 0, limit: 5, symbol: null, note: "Nothing is held." };
      if (worst >= 5) return { id: "SPREAD", verdict: "PASSED", value: worst, limit: 5, symbol: null, note: null };
      if (best < 5) return { id: "SPREAD", verdict: "FAILED", value: best, limit: 5, symbol: null, note: null };
      return { id: "SPREAD", verdict: "UNKNOWN", value: worst, limit: 5, symbol: null,
               note: `Somewhere between ${worst} and ${best} companies, because the contents of a fund held are not loaded.` };
    };
    return {
      dailyReturns: daily.length, daysNeeded: MIN_DAILY_RETURNS, volatility: enough ? round(yearly(mine) * 100) : null,
      sharpe: ratio(yearly(mine)), sortino: ratio(downside), riskFreeRate: RISK_FREE_PERCENT,
      drawdown: { max: round(worst.fall), peakAt: when(worst.peak), troughAt: when(worst.trough), recoveredAt: when(recovered), current: falls.at(-1).value, points: falls },
      benchmark: symbol ? {
        symbol, name: ticker(symbol).name, volatility: enough ? round(yearly(theirs) * 100) : null,
        beta: enough ? round(covariance / total(theirs, (r) => (r - mean(theirs)) ** 2)) : null,
      } : null,
      tail,
      spread: holdingSpread(holdings, invested),
      checks: holdings.length === 0 ? [] : [
        largestCompany(),
        spreadCheck(),
        atMost("CRYPTO", (crypto / totalValue) * 100, 20),
        atMost("FEES", (total(orders, (o) => o.feeAmount ?? 0) / amountPutIn) * 100, 1),
      ],
    };
  }

  /** What the worst 2.5% of days cost, and whether the history backs that up. Mirrors RiskService.tail. */
  function tailFigures(daily) {
    const asPercent = (e) => (e === null ? null : { valueAtRisk: round(e.valueAtRisk * 100), expectedShortfall: round(e.expectedShortfall * 100) });
    const shell = { tailPercent: BASEL_TAIL * 100, daysUsed: daily.length, daysNeeded: MIN_TAIL_RETURNS, observed: null, normal: null, tenDayShortfall: null, backtest: null, backtestDaysNeeded: TAIL_WINDOW + MIN_BACKTEST_DAYS };
    if (daily.length < MIN_TAIL_RETURNS) return shell;
    const observed = tailHistorical(daily, BASEL_TAIL);
    if (!observed) return shell;
    const walked = daily.length >= TAIL_WINDOW + MIN_BACKTEST_DAYS ? tailBacktest(daily, BASEL_TAIL, TAIL_WINDOW) : null;
    return {
      ...shell,
      observed: asPercent(observed),
      normal: asPercent(tailGaussian(daily, BASEL_TAIL)),
      tenDayShortfall: round(scaleOverDays(observed.expectedShortfall, 10) * 100),
      backtest: walked && {
        days: walked.days, breaches: walked.breaches, expectedBreaches: round(walked.expectedBreaches), windowDays: walked.windowDays,
        countStatistic: round(walked.countStatistic), countOk: walked.countOk,
        clusterStatistic: round(walked.clusterStatistic), clusterOk: walked.clusterOk,
        shortfallZ: walked.shortfallZ === null ? null : round(walked.shortfallZ), shortfallOk: walked.shortfallOk,
      },
    };
  }

  /** The same arithmetic the backend does, over the demo's own daily closes. */
  function holdingSpread(holdings, invested) {
    if (holdings.length < 2 || invested <= 0) return null;
    const day = 24 * 3600 * 1000;
    const closes = (symbol) =>
      Array.from({ length: 121 }, (_, i) => priceAt(symbol, clock() - (120 - i) * day));
    return diversification(
      holdings.map((h) => ({ symbol: h.symbol, weight: h.marketValue / invested, closes: closes(h.symbol) })),
    );
  }

  function performance() {
    const filled = orders.filter((o) => o.status === "FILLED");
    const closed = filled.filter((o) => o.type === "SELL").sort((a, b) => b.realizedPnL - a.realizedPnL);
    const trade = (o) => (o ? { orderId: o.id, symbol: o.symbol, quantity: o.quantity, realizedPnL: o.realizedPnL, executedAt: o.executedAt } : null);
    const { holdings } = portfolio();
    const bySymbol = [...new Set(filled.map((o) => o.symbol))].map((symbol) => {
      const mine = filled.filter((o) => o.symbol === symbol);
      const realizedPnL = round(total(mine, (o) => o.realizedPnL ?? 0));
      const unrealizedPnL = holdings.find((h) => h.symbol === symbol)?.gainLoss ?? 0;
      return { symbol, name: ticker(symbol).name, realizedPnL, unrealizedPnL, totalPnL: round(realizedPnL + unrealizedPnL), feesPaid: round(total(mine, (o) => o.feeAmount)), trades: mine.length };
    }).sort((a, b) => b.totalPnL - a.totalPnL);
    const sum = (key) => round(total(bySymbol, (s) => s[key]));
    const winners = closed.filter((o) => o.realizedPnL > 0).length;
    return {
      realizedPnL: sum("realizedPnL"), unrealizedPnL: sum("unrealizedPnL"), totalPnL: sum("totalPnL"), feesPaid: sum("feesPaid"), filledOrders: filled.length,
      closedTrades: closed.length, winningTrades: winners, winRate: closed.length ? round((winners / closed.length) * 100) : null,
      bestTrade: trade(closed[0]), worstTrade: trade(closed.at(-1)), bySymbol, dividendsReceived: 0,
    };
  }

  function rebalance() {
    const { holdings, totalValue, cashBalance } = portfolio();
    const wanted = new Map(targets.map((t) => [t.symbol, Number(t.percent)]));
    const percent = (value) => round((value / totalValue) * 100);
    const rows = [...new Set([...holdings.map((h) => h.symbol), ...wanted.keys()])].map((symbol) => {
      const h = holdings.find((x) => x.symbol === symbol);
      const price = priceAt(symbol, clock());
      const [value, targetPercent] = [h?.marketValue ?? 0, wanted.get(symbol) ?? 0];
      const currentPercent = percent(value);
      const gap = (totalValue * targetPercent) / 100 - value;
      const spend = gap - commission(Math.abs(gap));
      const quantity = gap < 0 ? Math.min(h.availableQuantity, targetPercent === 0 ? h.quantity : Math.floor((-gap / price) * 1e4) / 1e4) : Math.max(0, Math.floor((spend / price) * 1e4) / 1e4);
      const estimatedValue = round(quantity * price);
      const worthIt = wanted.size > 0 && Math.abs(currentPercent - targetPercent) >= 1 && estimatedValue >= 5;
      return { symbol, name: ticker(symbol).name, price, shares: h?.quantity ?? 0, value, currentPercent, targetPercent, trade: worthIt ? { type: gap < 0 ? "SELL" : "BUY", quantity, estimatedValue } : null };
    });
    return {
      hasTargets: wanted.size > 0, totalValue, toleranceBand: 1,
      cash: { value: cashBalance, currentPercent: percent(cashBalance), targetPercent: round(100 - total([...wanted.values()], (x) => x)) }, rows,
    };
  }

  function changes() {
    const now = clock();
    return TICKERS.map((t) => {
      const referenceAt = t.assetType === "CRYPTO" ? now - DAY : previousClose(now);
      const [price, referencePrice] = [priceAt(t.symbol, now), priceAt(t.symbol, referenceAt)];
      return {
        ...t, price, referencePrice, change: round(price - referencePrice), changePercent: round((price / referencePrice - 1) * 100),
        recordedAt: isoAt(t.assetType === "CRYPTO" ? now : lastTraded(now)), referenceAt: isoAt(referenceAt),
      };
    });
  }

  function prices(symbol, { range, points = 200, limit } = {}) {
    const now = clock();
    const crypto = ticker(symbol).assetType === "CRYPTO";
    const end = crypto ? now : lastTraded(now);
    if (limit) return Array.from({ length: Number(limit) }, (_, i) => ({ price: priceAt(symbol, end - i * 60000), recordedAt: isoAt(end - i * 60000) }));
    // A stock's day is its session; without a range it is the last day's worth, as a sparkline wants.
    const day = newYorkTime(new Date(end)).date;
    const start = !range || range === "1D" ? (crypto ? now - DAY : Math.min(opensAt(day), end - 3600000)) : now - (RANGES[range] ?? 730) * DAY;
    const count = Math.min(Number(points), range ? 300 : 40);
    const at = Array.from({ length: count }, (_, i) => Math.round(end - ((end - start) * i) / (count - 1)));
    const seen = new Set();
    return at.map((ms) => (crypto ? ms : lastTraded(ms))).filter((ms) => !seen.has(ms) && seen.add(ms)).map((ms) => ({ price: priceAt(symbol, ms), recordedAt: isoAt(ms) }));
  }

  // The account's past, traded at the prices of the time.
  const now = clock();
  for (const [daysAgo, size, symbol, note = null] of PAST) {
    let date = newYorkTime(new Date(now - daysAgo * DAY)).date;
    if (!isTradingDay(date)) date = nextTradingDay(date);
    const at = opensAt(date) + (47 + daysAgo) * 60000;
    const price = priceAt(symbol, at);
    const places = ticker(symbol).assetType === "CRYPTO" ? 4 : 1;
    const quantity = round(size > 0 ? size / price : -size * positions(at).get(symbol).quantity, places);
    fill(add({ symbol, type: size > 0 ? "BUY" : "SELL", quantity, note }, at), price, at);
  }
  // Something waiting, so the order book isn't empty: both sides of the NVDA position.
  const nvda = priceAt("NVDA", now);
  placeExits({ symbol: "NVDA", quantity: round(positions().get("NVDA").quantity / 2, 1), settlementCurrency: null, takeProfitPrice: round(nvda * 1.15), stopLossPrice: round(nvda * 0.88) }, now - 2 * DAY);
  notes.set("MSFT", { note: "Waiting for a better price", targetPrice: Math.round(priceAt("MSFT", now) * 0.94) });
  targets = [{ symbol: "SPY", percent: 35 }, { symbol: "NVDA", percent: 25 }, { symbol: "AAPL", percent: 15 }];
  alerts.push({ id: id(), symbol: "BTC", direction: "ABOVE", targetPrice: Math.round(priceAt("BTC", now) * 1.05), triggered: false, createdAt: isoAt(now - 3 * DAY), triggeredAt: null, movePercent: null, referencePrice: null });

  const find = (list, wantedId) => {
    const found = list.find((x) => x.id === Number(wantedId));
    if (!found) throw new Refused("That no longer exists", 404);
    return found;
  };
  const positive = (amount) => {
    if (!(Number(amount) > 0)) throw new Refused("The amount must be greater than zero");
    return Number(amount);
  };
  const shown = ({ held, ...order }) => order; // eslint-disable-line no-unused-vars

  /**
   * What the demo account's own record says about how it trades. The demo's orders are real
   * orders against made-up prices, so the same engine reads them as it would a real log.
   */
  function behaviour() {
    const now = clock();
    const fills = orders
      .filter((o) => o.status === "FILLED" && o.executedAt)
      .map((o) => ({ at: o.executedAt, symbol: o.symbol, buy: o.type === "BUY", quantity: Number(o.quantity), price: Number(o.price) }));
    const symbols = [...new Set(fills.map((f) => f.symbol))];
    const closes = {};
    for (const symbol of symbols) {
      const series = {};
      // A year of daily closes behind today, which is what the follow-up window needs.
      for (let back = 400; back >= 0; back--) {
        const at = now - back * 86_400_000;
        const day = new Date(at).toISOString().slice(0, 10);
        if (!isTradingDay(day)) continue;
        series[day] = priceAt(symbol, at);
      }
      closes[symbol] = series;
    }
    return behaviourMirror(fills, closes);
  }

  /** The day part of a moment, in UTC, which is what the money-weighted maths counts in. */
  function isoDay(at) {
    return new Date(at).toISOString().slice(0, 10);
  }

  /**
   * What the money earned, next to how the investments did, next to the same money in a benchmark.
   *
   * The cash the account opened with is the first contribution: leaving it out would say the
   * investor turned nothing into something.
   */
  function realReturn(symbol) {
    const now = clock();
    const today = isoDay(now);
    const openedAt = Date.parse(orders[0].executedAt) - 60000;
    const cashFlows = [
      { on: isoDay(openedAt), amount: START_CASH },
      ...flows().map((f) => ({ on: isoDay(f.at), amount: f.amount })),
    ].sort((a, b) => a.on.localeCompare(b.on));

    const nowWorth = portfolio().totalValue;
    const mine = moneyWeighted(cashFlows, nowWorth, today);
    const from = cashFlows[0].on;
    const days = Math.round((Date.parse(`${today}T00:00:00Z`) - Date.parse(`${from}T00:00:00Z`)) / DAY);
    const old = days >= 30;

    const points = history(null);
    const total = points.at(-1).growth / points[0].growth;
    const timeWeighted = old && total > 0 && days > 0 ? round((total ** (365 / days) - 1) * 100) : null;

    let matched = null;
    if (symbol) {
      const name = ticker(symbol).symbol;
      const counterfactual = matchedBenchmark(cashFlows, (day) => priceAt(name, Date.parse(`${day}T20:00:00Z`)), today);
      const difference = mine.available && counterfactual.rate.available
        ? round((mine.rate - counterfactual.rate.rate) * 100)
        : null;
      matched = {
        symbol: name,
        name: ticker(symbol).name,
        moneyWeighted: counterfactual.rate.available ? round(counterfactual.rate.rate * 100) : null,
        wouldBeWorth: Number.isFinite(counterfactual.endValue) ? round(counterfactual.endValue) : null,
        difference,
        missed: counterfactual.missed,
      };
    }

    const rate = old && mine.available ? round(mine.rate * 100) : null;
    const notes = [];
    if (rate !== null && timeWeighted !== null) {
      // One lump at the start makes the two measures the same thing by construction. Saying so is
      // more use than explaining a gap that is not on the screen.
      notes.push(cashFlows.filter((f) => f.amount !== 0).length <= 1
        ? "You paid in once, at the start, so what your money earned and what the investments earned " +
          "are the same number here. They only come apart once money goes in and out over time."
        : "The gap between your return and the investments' own return is not a score for your timing. " +
          "Paying money in regularly produces a gap all by itself, whatever the market then does. " +
          "The comparison worth reading is yours against the benchmark on the same cash flows, " +
          "because that holds the timing identical.");
    }
    if (!mine.unique) {
      notes.push(
        "Money went in, came out and went in again, so more than one yearly rate fits these flows. " +
        "The one shown solves the equation; it is not the only number that does."
      );
    }
    if (matched && matched.missed > 0) {
      notes.push(`${matched.missed} of your contributions are older than the price record for ${matched.symbol}, so the comparison leaves them out on both sides.`);
    }
    notes.push(
      "This is a paper-trading account. The prices in this demo are made up and the fills are modelled, so these " +
      "figures measure the decisions, not money that was ever at risk."
    );

    let headline;
    if (!old) {
      headline = `The account is ${days} ${days === 1 ? "day" : "days"} old. A yearly rate off that little would be arithmetic rather than information, so only the money is shown.`;
    } else if (rate === null) {
      headline = "There is no rate that fits these cash flows, so only the money is shown. What was made or lost is still exact.";
    } else if (!matched || matched.moneyWeighted === null || matched.difference === null) {
      headline = `Your money compounded at ${rate.toFixed(2)}% a year.`;
    } else if (Math.abs(matched.difference) < 0.5) {
      headline = `Your money compounded at ${rate.toFixed(2)}% a year. The same money in ${matched.symbol} would have come to much the same thing.`;
    } else {
      headline = `Your money compounded at ${rate.toFixed(2)}% a year. The same money, on the same days, in ${matched.symbol} would have compounded at ${matched.moneyWeighted.toFixed(2)}% \u2014 ${matched.difference > 0 ? "you are ahead by" : "you are behind by"} ${Math.abs(matched.difference).toFixed(2)} points a year.`;
    }

    return {
      from, to: today,
      moneyWeighted: rate,
      unique: mine.unique,
      timeWeighted,
      matched,
      paidIn: round(mine.paidIn),
      takenOut: round(mine.takenOut),
      nowWorth: round(nowWorth),
      profit: round(mine.profit),
      headline,
      notes,
    };
  }

  /**
   * Daily bars for a symbol, with the day's real high and low.
   *
   * The demo's price function is defined continuously in time, so sampling it through the trading
   * day gives the genuine high and low of that day in this world rather than invented ones.
   */
  function dailyBars(symbol, days) {
    const bars = [];
    let date = newYorkTime(new Date(clock() - days * DAY)).date;
    const today = newYorkTime(new Date(clock())).date;
    for (; date < today; date = addDays(date, 1)) {
      if (!isTradingDay(date)) continue;
      const open = opensAt(date);
      const close = closesAt(date);
      let high = -Infinity;
      let low = Infinity;
      // Every half hour through the session: enough to find the day's turning points.
      for (let at = open; at <= close; at += DAY / 48) {
        const price = priceAt(symbol, at);
        if (price > high) high = price;
        if (price < low) low = price;
      }
      bars.push({ high, low, close: priceAt(symbol, close) });
    }
    return bars;
  }

  /** The strategy lab, on a made-up market, the user's own file, or six years of this demo's closes. */
  function searchLab({ symbol, prices: rows, seed, ...search }) {
    if (seed != null) return labAnswer({ dates: null, closes: patternlessMarket(seed), ...search });
    if (rows) return labAnswer({ dates: rows.map((r) => r.date), closes: rows.map((r) => r.close), ...search });
    const { symbol: known } = ticker(symbol);
    const today = newYorkTime(new Date(clock())).date;
    const dates = [];
    for (let date = addDays(today, -6 * 365); date < today; date = addDays(date, 1)) if (isTradingDay(date)) dates.push(date);
    return labAnswer({ dates, closes: dates.map((date) => priceAt(known, closesAt(date))), ...search });
  }

  /**
   * What the account actually owns once the funds in it are opened up.
   *
   * The demo's fund list is deliberately partial, so this returns a range for the effective number
   * of holdings rather than a number, exactly as the server does against a real provider's feed.
   */
  function concentration() {
    const now = clock();
    const rows = [...positions()].map(([symbol, p]) => ({ symbol, value: p.quantity * priceAt(symbol, now) }));
    const funds = {};
    for (const { symbol } of rows) {
      if (FUNDS.has(symbol)) funds[symbol] = CONSTITUENTS[symbol] ?? [];
    }
    const look = lookThrough(rows, funds);
    const percent = (x) => round(x * 100);
    const name = (symbol) => (TICKERS.find((t) => t.symbol === symbol) ?? { name: symbol }).name;
    const biggest = look.exposures[0] ?? null;
    // One decimal in the prose, matching the screen: the second place would read as a measurement
    // on a figure whose range is often several whole companies wide.
    const count = (x) => x.toFixed(1);
    const spread = look.holdings.certain
      ? `Your money behaves like ${count(look.holdings.atLeast)} separate companies`
      : `Your money behaves like somewhere between ${count(look.holdings.atLeast)} and ${count(look.holdings.atMost)} separate companies`;
    const from = ` across ${rows.length} ${rows.length === 1 ? "position" : "positions"}.`;
    // Kept apart from the headline: the panel shows the range in large type already, so repeating
    // the same sentence under it would say everything twice.
    const finding =
      !biggest || biggest.share < 0.1
        ? null
        : `At least ${percent(biggest.share).toFixed(1)}% of your money is ${name(biggest.symbol)}`
          + `${biggest.through === "BOTH" ? ", which you hold directly and again inside a fund" : ""}.`;
    const headline =
      rows.length === 0
        ? "Nothing is held, so there is nothing to see through."
        : finding === null
          ? spread + from
          : `${spread}${from} ${finding}`;
    return {
      invested: round(look.invested),
      seenThrough: percent(look.seenThrough),
      unattributed: percent(look.unattributed),
      positions: rows.length,
      holdsAtLeast: round(look.holdings.atLeast),
      holdsAtMost: round(look.holdings.atMost),
      certain: look.holdings.certain,
      exposures: look.exposures.map((e) => ({
        symbol: e.symbol, name: name(e.symbol), share: percent(e.share),
        value: round(e.value), direct: round(e.direct), inside: round(e.inside),
        twice: e.through === "BOTH",
      })),
      overlaps: look.overlaps.map((o) => ({ one: o.one, other: o.other, atLeastShared: percent(o.atLeastShared) })),
      funds: Object.keys(funds).map((symbol) => ({
        symbol,
        name: name(symbol),
        covered: percent(funds[symbol].reduce((total, c) => total + c.weight, 0)),
        asOf: funds[symbol].length ? PUBLISHED_ON : null,
        source: funds[symbol].length ? "The demo's made-up fund list" : null,
        companies: funds[symbol].length,
      })),
      finding,
      headline,
      limitation:
        "Shares are floors, not estimates: money inside a fund whose constituents are not loaded could "
        + "hold more of the same companies, so every figure here can only go up as more is loaded. "
        + "The effective number of holdings is a range for the same reason, and the two ends meet "
        + "only when every fund held is fully known. Concentration is not by itself a mistake \u2014 a "
        + "deliberate bet is still a bet. What this rules out is holding one by accident.",
    };
  }

  /** Whether the stops on the open orders are far enough away to survive each share's movement. */
  function stopCheck(days) {
    const over = Math.max(1, Math.min(250, Number(days) || 20));
    const rows = [];
    for (const order of orders.filter((o) => o.status === "PENDING" && o.stopPrice > 0 && o.symbol)) {
      const price = priceAt(order.symbol, clock());
      const bars = dailyBars(order.symbol, 400);
      const verdict = judgeStop(price, order.stopPrice, bars, over);
      const percent = (x) => (Number.isFinite(x) ? round(x * 100) : null);
      rows.push({
        orderId: order.id,
        symbol: order.symbol,
        name: ticker(order.symbol).name,
        price: round(price),
        stopPrice: round(order.stopPrice),
        awayPercent: percent(verdict.stopFraction),
        atrMultiple: Number.isFinite(verdict.atrMultiple) ? round(verdict.atrMultiple) : null,
        dailyMovePercent: percent(verdict.movement.dailySigma),
        modelChance: percent(verdict.modelChance),
        historicalChance: percent(verdict.historicalChance),
        windows: verdict.windows,
        insideTheNoise: verdict.insideTheNoise,
        tailsMatter: verdict.tailsMatter,
        verdict: verdict.verdict,
      });
    }
    rows.sort((a, b) => (b.historicalChance ?? b.modelChance ?? -1) - (a.historicalChance ?? a.modelChance ?? -1));
    const inside = rows.filter((r) => r.insideTheNoise).length;

    let headline;
    if (rows.length === 0) headline = "No open order has a stop on it.";
    else if (inside === 0) headline = `Every stop is outside its share's ordinary movement over ${over} days.`;
    else {
      const which = rows.filter((r) => r.insideTheNoise).map((r) => r.symbol).join(", ");
      headline = `${inside} ${inside === 1 ? "stop is" : "stops are"} inside the share's ordinary movement over ${over} days (${which}): more likely than not to be touched on an average stretch rather than a bad one.`;
    }

    return {
      stops: rows,
      insideTheNoise: inside,
      days: over,
      headline,
      limitation:
        "These say how often ordinary movement would reach the stop, from this share's own record and " +
        "from a random walk with no trend. Neither knows anything about the company, and neither is a " +
        "view on whether the stop is in the right place: a stop that is often touched may still be " +
        "exactly where you want it if being wrong early is what you are paying for. What they rule out " +
        "is a stop that is touched by a quiet week.",
    };
  }

  /**
   * What the account's cash is really worth once settlement is taken into account, and where the history spent
   * money that had not arrived. The arithmetic is in settlement.js, which the backend's copy is held to as well.
   */
  function settlement() {
    const asOf = isoAt(clock()).slice(0, 10);
    const filled = orders.filter((o) => o.status === "FILLED" && o.executedAt);

    // The cash a trade moved comes from its BUY and SELL rows, not from the order: the commission has rows of
    // its own, and taking both would charge it twice.
    const cashByOrder = new Map();
    const currencyByOrder = new Map();
    for (const t of transactions) {
      if (t.type !== "BUY" && t.type !== "SELL") continue;
      if (t.relatedOrderId == null) continue;
      cashByOrder.set(t.relatedOrderId, round((cashByOrder.get(t.relatedOrderId) ?? 0) + Math.abs(t.amount), 4));
      if (!currencyByOrder.has(t.relatedOrderId)) currencyByOrder.set(t.relatedOrderId, t.currency ?? "USD");
    }

    const fills = filled
      .filter((o) => cashByOrder.has(o.id))
      .map((o) => {
        const venue = ticker(o.symbol).assetType === "CRYPTO" ? "CRYPTO" : "US";
        const tradeDate = o.executedAt.slice(0, 10);
        return {
          orderId: o.id, symbol: o.symbol, buy: o.type === "BUY", quantity: o.quantity,
          amount: cashByOrder.get(o.id), currency: currencyByOrder.get(o.id) ?? "USD",
          tradeDate, settlementDate: settlementDate(venue, tradeDate),
        };
      });

    const movements = transactions
      .filter((t) => t.type !== "BUY" && t.type !== "SELL")
      .map((t) => ({
        date: t.createdAt.slice(0, 10),
        currency: t.currency ?? "USD",
        // DEPOSIT and DIVIDEND come in, WITHDRAWAL goes out; fees and conversions are already signed.
        amount: t.type === "DEPOSIT" || t.type === "DIVIDEND" ? Math.abs(t.amount)
          : t.type === "WITHDRAWAL" ? -Math.abs(t.amount) : t.amount,
      }));

    const report = replaySettlement({}, fills, movements, asOf);
    const inWindow = new Set(violationsInWindow(report.violations, asOf).map((v) => v.sellOrderId));
    const days = (from, to) => Math.round((Date.parse(to) - Date.parse(from)) / 86400000);

    const currencies = [...new Set([...Object.keys(report.settled), ...Object.keys(report.unsettled)])]
      .sort()
      .map((currency) => ({
        currency,
        settled: round(report.settled[currency] ?? 0, 4),
        unsettled: round(report.unsettled[currency] ?? 0, 4),
        total: round((report.settled[currency] ?? 0) + (report.unsettled[currency] ?? 0), 4),
      }))
      .filter((c) => c.settled !== 0 || c.unsettled !== 0);

    return {
      asOf,
      currencies,
      pending: report.pending.map((p) => ({
        orderId: p.orderId, symbol: p.symbol, amount: p.amount, currency: p.currency,
        tradeDate: p.tradeDate, settlementDate: p.settlementDate, daysAway: days(asOf, p.settlementDate),
      })),
      violations: [...report.violations].reverse().map((v) => ({ ...v, withinYear: inWindow.has(v.sellOrderId) })),
      violationsInYear: inWindow.size,
      restrictedUntil: report.restrictedUntil,
    };
  }

  return {
    tick, portfolio, books, tax, history, benchmark, risk, performance, rebalance, changes, prices, positions, realReturn, stopCheck, concentration, settlement, searchLab,
    mirror: behaviour,
    subscribe: (listener) => (listeners.add(listener), () => listeners.delete(listener)),
    status: () => ({ stocks: marketStatus(clock()), crypto: { open: true, nextOpen: null, nextClose: null } }),
    executionCost: (symbol, side, quantity) => {
      const now = clock();
      const { symbol: known } = ticker(symbol);
      return demoEstimate(known, side, Number(quantity), now, priceAt(known, now));
    },
    orders: () => orders.map(shown).reverse(),
    place: (request) => shown(place(request)),
    replace(orderId, terms) {
      const old = find(orders, orderId);
      if (old.status !== "PENDING") throw new Refused("Only pending orders can be changed");
      const other = orders.find((o) => o.id === old.linkedOrderId) ?? null; // the same shares, so not in the way
      const held = old.held;
      cancel(old);
      try {
        const next = place({ ...old, ...terms, takeProfitPrice: old.type === "BUY" ? old.takeProfitPrice : null, stopLossPrice: old.type === "BUY" ? old.stopLossPrice : null }, other);
        if (other) [next.linkedOrderId, other.linkedOrderId] = [other.id, next.id];
        next.note = old.note;
        return shown(next);
      } catch (error) {
        Object.assign(old, { status: "PENDING", held });
        throw error;
      }
    },
    cancel(orderId) {
      const order = find(orders, orderId);
      if (order.status !== "PENDING") throw new Refused("Only pending orders can be cancelled");
      cancel(order);
      const other = orders.find((o) => o.id === order.linkedOrderId);
      if (other) other.linkedOrderId = null;
      return shown(order);
    },
    note(orderId, note) {
      const order = find(orders, orderId);
      order.note = note?.trim() || null;
      return shown(order);
    },
    transactions: () => [...transactions].reverse().sort((a, b) => b.createdAt.localeCompare(a.createdAt)),
    wallets: () => Object.keys(wallets).map((currency) => ({ currency, balance: round(wallets[currency]), reserved: reserved(currency), available: available(currency) })),
    fxRates: () => Object.keys(USD_PER).flatMap((baseCurrency) => Object.keys(USD_PER).filter((c) => c !== baseCurrency)
      .map((quoteCurrency) => ({ baseCurrency, quoteCurrency, rate: round(USD_PER[baseCurrency] / USD_PER[quoteCurrency], 6), updatedAt: isoAt(clock()) }))),
    deposit(currency, amount) {
      record("DEPOSIT", currency, positive(amount), "Deposit", clock());
    },
    withdraw(currency, amount) {
      if (positive(amount) > available(currency)) throw new Refused(`${available(currency).toFixed(2)} ${currency} is available`);
      record("WITHDRAWAL", currency, -Number(amount), "Withdrawal", clock());
    },
    convert({ fromCurrency, toCurrency, amount }) {
      if (positive(amount) > available(fromCurrency)) throw new Refused(`${available(fromCurrency).toFixed(2)} ${fromCurrency} is available`);
      const rate = USD_PER[fromCurrency] / USD_PER[toCurrency];
      const rateApplied = round(rate * (1 - FX_SPREAD), 6);
      const amountCredited = round(amount * rateApplied);
      const text = `Converted ${fromCurrency} to ${toCurrency}`;
      record("CONVERSION", fromCurrency, -Number(amount), text, clock());
      record("CONVERSION", toCurrency, amountCredited, text, clock());
      return { fromCurrency, toCurrency, amountDebited: Number(amount), amountCredited, rateApplied, fee: round(amount * rate - amountCredited) };
    },
    recurring: () => recurring,
    addRecurring({ symbol, amount, frequency, settlementCurrency = null }) {
      const days = { DAILY: 1, WEEKLY: 7, MONTHLY: 30 }[frequency];
      const order = { id: id(), symbol: ticker(symbol).symbol, amount: positive(amount), settlementCurrency, frequency, nextRunAt: isoAt(clock() + days * DAY), active: true, createdAt: isoAt(clock()) };
      recurring = [...recurring, order];
      return order;
    },
    removeRecurring: (wantedId) => void (recurring = recurring.filter((r) => r.id !== Number(wantedId))),
    alerts: () => [...alerts].reverse(),
    addAlert({ symbol, direction, targetPrice, movePercent }) {
      const price = priceAt(ticker(symbol).symbol, clock());
      const target = targetPrice ?? round(price * (1 + ((direction === "ABOVE" ? 1 : -1) * movePercent) / 100));
      const alert = { id: id(), symbol, direction, targetPrice: Number(target), triggered: false, createdAt: isoAt(clock()), triggeredAt: null, movePercent: movePercent ?? null, referencePrice: movePercent ? price : null };
      alerts = [...alerts, alert];
      return alert;
    },
    removeAlert: (wantedId) => void (alerts = alerts.filter((a) => a.id !== Number(wantedId))),
    watchlist: () => [...notes].map(([symbol, saved]) => ({ ...ticker(symbol), currentPrice: priceAt(symbol, clock()), addedAt: isoAt(clock() - 30 * DAY), ...saved })),
    saveNote(symbol, { note, targetPrice }) {
      notes.set(ticker(symbol).symbol, { note: note?.trim() || null, targetPrice: targetPrice ? Number(targetPrice) : null });
      return this.watchlist().find((w) => w.symbol === symbol);
    },
    setTargets(next) {
      if (total(next, (t) => Number(t.percent)) > 100) throw new Refused("The targets add up to more than 100%");
      targets = next.filter((t) => Number(t.percent) > 0);
      return rebalance();
    },
    ticker,
  };
}
