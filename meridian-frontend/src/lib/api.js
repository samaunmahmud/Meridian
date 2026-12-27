import { API_BASE as BASE_URL } from "./config";
import { inDemo, setDemo } from "./demoMode";
import { sendOnce } from "./sendOnce";

// Sessions live in an HttpOnly cookie that the server sets on login. Page
// scripts can't read it (so an XSS bug can't steal it), and this file never
// touches a token: every request just asks the browser to include cookies.
// Older versions kept a token in localStorage — clear any that's left over.
try {
  localStorage.removeItem("meridian_token");
  localStorage.removeItem("meridian_email");
} catch {
  // storage unavailable (private mode etc.) — nothing to clean up
}

const UNREACHABLE = "Cannot reach Meridian. Check your connection and try again.";

// Errors carry the HTTP status as `status`; 0 means the server could not be reached at all.
function apiError(message, status) {
  const err = new Error(message);
  err.status = status;
  return err;
}

/** True when an error means the server is down or unreachable, not that the request was refused. */
export function isServerUnavailable(err) {
  return err?.status === 0 || err?.status >= 500;
}

async function apiFetch(path, options = {}) {
  if (inDemo()) return (await import("../demo/api")).answer(path, options);
  let res;
  try {
    res = await fetch(`${BASE_URL}${path}`, {
      ...options,
      credentials: "include",
      headers: {
        "Content-Type": "application/json",
        // Custom header the server requires on cookie-authenticated requests
        // that change data: another website can't add it, so it can't forge them.
        "X-Requested-With": "meridian",
        ...options.headers,
      },
    });
  } catch {
    throw apiError(UNREACHABLE, 0);
  }

  // A 401 on a normal call means the session ended. On the auth calls it just
  // means "wrong password" / "not signed in", which the caller handles itself.
  if (res.status === 401 && !path.startsWith("/auth/")) {
    window.dispatchEvent(new Event("meridian:session-expired"));
    throw apiError("Your session has expired. Please log in again.", 401);
  }

  if (!res.ok) {
    const body = await res.json().catch(() => null);
    const err = apiError(body?.message || "Request failed", res.status);
    // Meridian explained itself, so this isn't a proxy answering for a server that is down.
    err.explained = Boolean(body?.message);
    throw err;
  }

  let text;
  try {
    text = await res.text();
  } catch {
    throw apiError(UNREACHABLE, 0); // the connection dropped half-way through the answer
  }
  return text ? JSON.parse(text) : null;
}

/** For requests that move money: if the answer is lost, it is asked for again without doing the work twice. */
function moveMoney(path, method, request) {
  const body = JSON.stringify(request);
  if (inDemo()) return apiFetch(path, { method, body });
  return sendOnce(`${method} ${path} ${body}`, (key) => apiFetch(path, { method, body, headers: { "Idempotency-Key": key } }));
}

/** Who is signed in? Rejects if nobody is. Used once on page load. */
export function getMe() {
  return apiFetch("/auth/me");
}

/** Starts the demo in this tab: a fresh made-up account that needs no server. */
export async function startDemo() {
  (await import("../demo/api")).reset();
  setDemo(true);
  return getMe();
}

export function logout() {
  if (inDemo()) {
    setDemo(false);
    return Promise.resolve(null);
  }
  return apiFetch("/auth/logout", { method: "POST" });
}

export function register(email, password) {
  return apiFetch("/auth/register", { method: "POST", body: JSON.stringify({ email, password }) });
}

export function login(email, password) {
  return apiFetch("/auth/login", { method: "POST", body: JSON.stringify({ email, password }) });
}

export function forgotPassword(email) {
  return apiFetch("/auth/forgot-password", { method: "POST", body: JSON.stringify({ email }) });
}

export function resetPassword(token, password) {
  return apiFetch("/auth/reset-password", { method: "POST", body: JSON.stringify({ token, password }) });
}

export function verifyEmail(token) {
  return apiFetch("/auth/verify-email", { method: "POST", body: JSON.stringify({ token }) });
}

export function resendVerification() {
  return apiFetch("/auth/resend-verification", { method: "POST" });
}

/** Needs the current password. Other sessions end; this one gets a new cookie. */
export function changePassword(currentPassword, newPassword) {
  return apiFetch("/auth/change-password", {
    method: "POST",
    body: JSON.stringify({ currentPassword, newPassword }),
  });
}

/** Deletes the account and everything in it, then signs out. */
export function deleteAccount(password) {
  return apiFetch("/auth/account", { method: "DELETE", body: JSON.stringify({ password }) });
}

/** Whether stocks and crypto can be traded right now: { stocks: {open, nextOpen, nextClose}, crypto: {...} }. */
export function getMarketStatus() {
  return apiFetch("/market/status");
}

/**
 * Biggest moves today: { gainers: [...], losers: [...] }, each row { symbol, name, exchange, assetType, price,
 * referencePrice, change, changePercent, recordedAt, referenceAt }. Stocks move from the previous close,
 * crypto over 24 hours.
 */
/** What a market order of this size would cost beyond the price on the screen, before placing it. */
export function getExecutionCost(symbol, side, quantity) {
  return apiFetch(`/market/${encodeURIComponent(symbol)}/execution-cost?side=${side}&quantity=${quantity}`);
}

export function getMovers(limit = 5) {
  return apiFetch(`/market/movers?limit=${limit}`);
}

/** Today's move for every ticker that has one (same rows and measure as getMovers), in no order. */
export function getChanges() {
  return apiFetch("/market/changes");
}

export function getTickers() {
  return apiFetch("/tickers");
}

export function searchTickers(query) {
  return apiFetch(`/tickers/search?q=${encodeURIComponent(query)}`);
}

export function addTicker(symbol, name, exchange) {
  return apiFetch("/tickers", { method: "POST", body: JSON.stringify({ symbol, name, exchange }) });
}

/**
 * Prices for a stock, newest first. `range` is "1D" | "1W" | "1M" | "3M" | "1Y" | "ALL", `points` caps how many
 * come back (evenly thinned), `limit` asks for just the newest N.
 */
export function getPrices(symbol, { range, points, limit } = {}) {
  const query = new URLSearchParams();
  if (range) query.set("range", range);
  if (points) query.set("points", points);
  if (limit) query.set("limit", limit);
  const qs = query.toString();
  return apiFetch(`/prices/${encodeURIComponent(symbol)}${qs ? `?${qs}` : ""}`);
}

/**
 * Recent news about a tracked ticker, newest first (at most 10): [{ headline, summary, source, url, imageUrl,
 * publishedAt, sentiment }]. `summary`, `source`, `imageUrl`, `publishedAt` and `sentiment` ("Bullish" | "Bearish" |
 * "Neutral") may be null.
 */
export function getNews(symbol) {
  return apiFetch(`/news/${encodeURIComponent(symbol)}`);
}

/**
 * A stock's cash dividends in USD: { symbol, dividends: [{ exDate, payDate, amount }] (newest ex-date first,
 * announced ones included), trailingYearPerShare, received (what this account has been paid by it) }.
 */
export function getDividends(symbol) {
  return apiFetch(`/dividends/${encodeURIComponent(symbol)}`);
}

/**
 * The portfolio next to its target allocation: { hasTargets, totalValue, toleranceBand, cash: { value,
 * currentPercent, targetPercent }, rows: [{ symbol, name, price, shares, value, currentPercent, targetPercent,
 * trade: { type, quantity, estimatedValue } | null }] }.
 */
export function getRebalancePlan() {
  return apiFetch("/portfolio/rebalance");
}

/** Replaces every target ([{ symbol, percent }]; the rest is cash) and returns the new plan. */
export function setTargets(targets) {
  return apiFetch("/portfolio/targets", { method: "PUT", body: JSON.stringify({ targets }) });
}

/** Your watchlist entries: [{ symbol, name, currentPrice, addedAt, note, targetPrice }]. */
export function getWatchlist() {
  return apiFetch("/watchlist");
}

/** Saves your note and target price on a stock (null or blank clears them); adds it to your watchlist. */
export function saveWatchlistNote(symbol, note, targetPrice) {
  return apiFetch(`/watchlist/${encodeURIComponent(symbol)}`, {
    method: "PUT",
    body: JSON.stringify({ note, targetPrice }),
  });
}

export function getPortfolio() {
  return apiFetch("/portfolio");
}

/** Portfolio value over time, oldest first; `range` is "1D" | "1W" | "1M" | "3M" | "1Y" | "ALL" (default all). */
export function getPortfolioHistory(range) {
  return apiFetch(`/portfolio/history${range ? `?range=${encodeURIComponent(range)}` : ""}`);
}

/**
 * Profit and loss in USD: { realizedPnL, unrealizedPnL, totalPnL, feesPaid, filledOrders, closedTrades,
 * winningTrades, winRate (null before any sell), bestTrade, worstTrade, bySymbol: [...] }.
 */
export function getPerformance() {
  return apiFetch("/portfolio/performance");
}

/**
 * The portfolio's time-weighted return next to `symbol`'s move over `range` ("1D" | "1W" | "1M" | "3M" | "1Y" | "ALL"):
 * { symbol, name, portfolioReturn, benchmarkReturn, points: [{ at, portfolio, benchmark }] }, all in % since the
 * window's first point. `benchmark` is null before the ticker had a price; the totals are null with too little history.
 */
export function getBenchmark(symbol, range) {
  const query = new URLSearchParams({ symbol });
  if (range) query.set("range", range);
  return apiFetch(`/portfolio/benchmark?${query}`);
}

/**
 * How bumpy the ride has been over `range`, and how today's money is spread: { dailyReturns, daysNeeded, volatility,
 * sharpe, sortino, riskFreeRate, drawdown: { max, peakAt, troughAt, recoveredAt, current, points }, benchmark:
 * { symbol, name, beta, volatility }, checks: [{ id, passed, value, limit, symbol }] }. Anything that can't be worked
 * out yet is null. `symbol` (optional) is the ticker to measure beta against.
 */
export function getRisk(range, symbol) {
  const query = new URLSearchParams({ range });
  if (symbol) query.set("symbol", symbol);
  return apiFetch(`/portfolio/risk?${query}`);
}

/**
 * What your own trade log says about how you trade: the disposition effect, measured.
 *
 * Every other paper platform reports the score. This reports the behaviour, which is the thing a
 * simulator is actually able to teach you.
 */
export function getMirror() {
  return apiFetch("/portfolio/mirror");
}

/**
 * What the money earned, which is not the same question as how the investments did.
 *
 * `symbol` names a benchmark to run the same cash flows through, on the same days. That pairing is
 * the only fair comparison of the two.
 */
export function getRealReturn(symbol) {
  return apiFetch(`/portfolio/real-return${symbol ? `?symbol=${encodeURIComponent(symbol)}` : ""}`);
}

/**
 * Whether the stops on the open orders are far enough away to survive each share's own movement.
 *
 * `days` is the holding period the figures are quoted over; twenty by default, about a trading month.
 */
export function getStopCheck(days) {
  return apiFetch(`/portfolio/stops${days ? `?days=${encodeURIComponent(days)}` : ""}`);
}

/**
 * What the portfolio owns once the funds in it are opened up.
 *
 * Shares come back as floors and the effective holdings figure as a range, because published
 * constituent lists stop at the top holdings.
 */
export function getConcentration() {
  return apiFetch("/portfolio/concentration");
}

/**
 * What the cash is really worth once settlement is taken into account: { asOf, currencies: [{ currency, settled,
 * unsettled, total }], pending: [{ orderId, symbol, amount, currency, tradeDate, settlementDate, daysAway }],
 * violations: [{ sellOrderId, buyOrderId, symbol, currency, tradeDate, fundsSettleOn, unsettledUsed, withinYear }],
 * violationsInYear, restrictedUntil }. Read-only: nothing here holds an order up.
 */
export function getSettlement() {
  return apiFetch("/portfolio/settlement");
}

/**
 * Tries every setting of the chosen ideas on one price history and says whether the best was luck.
 *
 * `search` is { symbol } or { prices: [{ date, close }] } or { seed }, with { families, costBps, searches }. The answer's
 * `verdict` is "NOT_ENOUGH", "LUCK" or "PATTERN"; everything from `best` on is null for the first.
 */
export async function searchLab(search) {
  // The demo does this work in the page itself, so give the page a moment to say that it has started.
  if (inDemo()) await new Promise((resolve) => setTimeout(resolve, 50));
  return apiFetch("/lab/search", { method: "POST", body: JSON.stringify(search) });
}

export function getOrders() {
  return apiFetch("/orders");
}

// settlementCurrency: which wallet the order pays from / is paid into (null = USD).
// trailPercent: TRAILING_STOP only — the stop follows the highest price this many % below it.
// exits: { takeProfitPrice, stopLossPrice }. On a buy they are placed once it fills; on a limit or stop-loss sell the
// one it doesn't already have makes a pair, where whichever fills first cancels the other.
export function placeOrder(symbol, type, quantity, kind = "MARKET", limitPrice = null, stopPrice = null, settlementCurrency = null, trailPercent = null, exits = {}) {
  return moveMoney("/orders", "POST", { symbol, type, kind, quantity, limitPrice, stopPrice, settlementCurrency, trailPercent, ...exits });
}

/** Replaces a pending order with new terms ({ quantity, limitPrice, stopPrice, trailPercent }); returns the new order. */
export function replaceOrder(id, terms) {
  return moveMoney(`/orders/${id}`, "PUT", terms);
}

/** Sets the user's note on an order; an empty note removes it. Returns the order. */
export function setOrderNote(id, note) {
  return apiFetch(`/orders/${id}/note`, { method: "PUT", body: JSON.stringify({ note }) });
}

export function cancelOrder(id) {
  return apiFetch(`/orders/${id}`, { method: "DELETE" });
}

/** The UK capital gains report for a tax year such as "2026-27" (the current one without it), in pounds. */
export function getTaxReport(year) {
  return apiFetch(`/portfolio/tax${year ? `?year=${encodeURIComponent(year)}` : ""}`);
}

export function checkBooks() {
  return apiFetch("/portfolio/books");
}

export function getTransactions() {
  return apiFetch("/portfolio/transactions");
}

export function getWallets() {
  return apiFetch("/wallets");
}

export function convertCurrency(fromCurrency, toCurrency, amount) {
  return moveMoney("/wallets/convert", "POST", { fromCurrency, toCurrency, amount });
}

export function depositToWallet(currency, amount) {
  return moveMoney("/wallets/deposit", "POST", { currency, amount });
}

export function withdrawFromWallet(currency, amount) {
  return moveMoney("/wallets/withdraw", "POST", { currency, amount });
}

export function getFxRates() {
  return apiFetch("/fx-rates");
}

export function getRecurringOrders() {
  return apiFetch("/recurring-orders");
}

export function createRecurringOrder(symbol, amount, frequency, settlementCurrency = null) {
  return moveMoney("/recurring-orders", "POST", { symbol, amount, frequency, settlementCurrency });
}

export function deleteRecurringOrder(id) {
  return apiFetch(`/recurring-orders/${id}`, { method: "DELETE" });
}

export function getAlerts() {
  return apiFetch("/alerts");
}

/** Set `targetPrice`, or leave it null and give `movePercent` for "tell me if it moves this % from now". */
export function createAlert(symbol, direction, targetPrice, movePercent = null) {
  return apiFetch("/alerts", { method: "POST", body: JSON.stringify({ symbol, direction, targetPrice, movePercent }) });
}

export function deleteAlert(id) {
  return apiFetch(`/alerts/${id}`, { method: "DELETE" });
}
