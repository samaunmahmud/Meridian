// Answers lib/api.js from the demo exchange instead of the server.
import { createExchange, Refused } from "./exchange";
import { TICKERS } from "./prices";

const TICK_MS = 3000;
export const DEMO_EMAIL = "demo@meridian.example";

let exchange = null;
let timer = null;

function current() {
  exchange ??= createExchange();
  return exchange;
}

/** Live messages, in the shape the WebSocket sends. Prices only move while someone is listening. */
export function subscribe(listener) {
  const stop = current().subscribe(listener);
  timer ??= setInterval(() => current().tick(), TICK_MS);
  return () => {
    stop();
    clearInterval(timer);
    timer = null;
  };
}

export function reset() {
  exchange = null;
}

const history = (range) => current().history(range).map((p) => ({ totalValue: Math.round(p.value * 100) / 100, recordedAt: new Date(p.at).toISOString(), amountPutIn: Math.round(p.putIn * 100) / 100 }));

const ROUTES = {
  "GET /auth/me": () => ({ email: DEMO_EMAIL, emailVerified: true }),
  "GET /market/status": () => current().status(),
  "GET /market/changes": () => current().changes(),
  "GET /market/movers": ({ query }) => {
    const rows = current().changes().sort((a, b) => b.changePercent - a.changePercent);
    const limit = Number(query.limit ?? 5);
    return { gainers: rows.filter((r) => r.changePercent > 0).slice(0, limit), losers: rows.filter((r) => r.changePercent < 0).reverse().slice(0, limit) };
  },
  "GET /market/:id/execution-cost": ({ id, query }) => current().executionCost(id, query.side, query.quantity),
  "GET /tickers": () => TICKERS,
  "GET /tickers/search": () => [],
  "GET /prices/:id": ({ id, query }) => current().prices(id, query),
  // Nothing is made up about real companies beyond a price, so the demo has no news and no dividends.
  "GET /news/:id": () => [],
  "GET /dividends/:id": ({ id }) => ({ symbol: id, dividends: [], trailingYearPerShare: null, received: 0 }),
  "GET /watchlist": () => current().watchlist(),
  "PUT /watchlist/:id": ({ id, body }) => current().saveNote(id, body),
  "GET /portfolio": () => current().portfolio(),
  "GET /portfolio/history": ({ query }) => history(query.range),
  "GET /portfolio/performance": () => current().performance(),
  "GET /portfolio/benchmark": ({ query }) => current().benchmark(query.symbol, query.range),
  "GET /portfolio/risk": ({ query }) => current().risk(query.range, query.symbol),
  "GET /portfolio/settlement": () => current().settlement(),
  "GET /portfolio/rebalance": () => current().rebalance(),
  "GET /portfolio/mirror": () => current().mirror(),
  "GET /portfolio/real-return": ({ query }) => current().realReturn(query.symbol),
  "GET /portfolio/stops": ({ query }) => current().stopCheck(query.days),
  "GET /portfolio/concentration": () => current().concentration(),
  "PUT /portfolio/targets": ({ body }) => current().setTargets(body.targets),
  "GET /portfolio/tax": ({ query }) => current().tax(query.year),
  "GET /portfolio/books": () => current().books(),
  "GET /portfolio/transactions": () => current().transactions(),
  "POST /lab/search": ({ body }) => current().searchLab(body),
  "GET /orders": () => current().orders(),
  "POST /orders": ({ body }) => current().place(body),
  "PUT /orders/:id": ({ id, body }) => current().replace(id, body),
  "PUT /orders/:id/note": ({ id, body }) => current().note(id, body.note),
  "DELETE /orders/:id": ({ id }) => current().cancel(id),
  "GET /wallets": () => current().wallets(),
  "POST /wallets/convert": ({ body }) => current().convert(body),
  "POST /wallets/deposit": ({ body }) => (current().deposit(body.currency, body.amount), current().wallets()),
  "POST /wallets/withdraw": ({ body }) => (current().withdraw(body.currency, body.amount), current().wallets()),
  "GET /fx-rates": () => current().fxRates(),
  "GET /recurring-orders": () => current().recurring(),
  "POST /recurring-orders": ({ body }) => current().addRecurring(body),
  "DELETE /recurring-orders/:id": ({ id }) => current().removeRecurring(id),
  "GET /alerts": () => current().alerts(),
  "POST /alerts": ({ body }) => current().addAlert(body),
  "DELETE /alerts/:id": ({ id }) => current().removeAlert(id),
};

/** @returns what the API would answer; throws an error with a `status` when it would refuse. */
export function answer(path, { method = "GET", body } = {}) {
  const [pathname, search] = path.split("?");
  const parts = pathname.split("/");
  const route = ROUTES[`${method} ${pathname}`] ?? ROUTES[`${method} ${[...parts.slice(0, 2), ":id", ...parts.slice(3)].join("/")}`];
  if (!route) throw new Refused("The demo doesn't include this. Create an account to use it.", 403);
  return route({ id: decodeURIComponent(parts[2] ?? ""), query: Object.fromEntries(new URLSearchParams(search)), body: body ? JSON.parse(body) : {} }) ?? null;
}
