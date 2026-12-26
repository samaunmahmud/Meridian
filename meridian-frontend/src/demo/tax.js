// The demo's UK capital gains, by the same rules as the server's CapitalGains.java and TaxReportService.java. Both are
// tested against HMRC's own examples in meridian-backend/src/test/resources/hmrc-examples.json.
import { addDays } from "./calendar";

const BUY_BACK_DAYS = 30;
const RATES = { 2025: [3000, 18, 24], 2026: [3000, 18, 24] }; // as TaxYear.java
const DUST = 1e-9; // shares are ordinary numbers here, so allow for their rounding

const pence = (n) => Math.round((Math.abs(n) + Number.EPSILON) * 100) / 100 * Math.sign(n);
const shares = (n) => Math.round(n * 1e8) / 1e8;
const sum = (list, of) => pence(list.reduce((total, x) => total + of(x), 0));
const ukDate = new Intl.DateTimeFormat("en-CA", { timeZone: "Europe/London", year: "numeric", month: "2-digit", day: "2-digit" });

/** @param trades of one stock: { buy, date, quantity, value, fee }, in any order */
export function capitalGains(trades) {
  const days = new Map();
  for (const t of [...trades].sort((a, b) => a.date.localeCompare(b.date))) {
    if (!days.has(t.date)) days.set(t.date, { date: t.date, bought: 0, cost: 0, boughtLeft: 0, sold: 0, proceeds: 0, fee: 0, soldLeft: 0, matches: [] });
    const day = days.get(t.date);
    if (t.buy) {
      day.bought = day.boughtLeft = shares(day.bought + t.quantity);
      day.cost += t.value + t.fee;
    } else {
      day.sold = day.soldLeft = shares(day.sold + t.quantity);
      day.proceeds += t.value;
      day.fee += t.fee;
    }
  }
  const match = (sale, purchase, rule) => {
    const quantity = Math.min(sale.soldLeft, purchase.boughtLeft);
    if (quantity <= DUST) return;
    sale.matches.push({ rule, boughtOn: purchase.date, quantity: shares(quantity), cost: (purchase.cost * quantity) / purchase.bought });
    sale.soldLeft = shares(sale.soldLeft - quantity);
    purchase.boughtLeft = shares(purchase.boughtLeft - quantity);
  };
  const all = [...days.values()];
  for (const day of all) match(day, day, "SAME_DAY");
  for (const day of all) {
    const last = addDays(day.date, BUY_BACK_DAYS);
    for (const later of all) if (later.date > day.date && later.date <= last) match(day, later, "THIRTY_DAYS");
  }
  const pool = { quantity: 0, cost: 0 };
  for (const day of all) {
    if (day.boughtLeft > DUST) {
      pool.quantity = shares(pool.quantity + day.boughtLeft);
      pool.cost += (day.cost * day.boughtLeft) / day.bought;
    }
    if (day.soldLeft > DUST) {
      const cost = day.soldLeft >= pool.quantity ? pool.cost : (pool.cost * day.soldLeft) / pool.quantity;
      day.matches.push({ rule: "POOL", boughtOn: null, quantity: day.soldLeft, cost });
      pool.quantity = shares(pool.quantity - day.soldLeft);
      pool.cost -= cost;
    }
  }
  const disposals = all.filter((d) => d.sold > 0).map((d) => {
    const matches = d.matches.map((m) => ({ ...m, cost: pence(m.cost) }));
    const [proceeds, fee] = [pence(d.proceeds), pence(d.fee)];
    const costs = pence(fee + sum(matches, (m) => m.cost));
    return { date: d.date, quantity: d.sold, proceeds, costs, fee, gain: pence(proceeds - costs), matches };
  });
  return { disposals, pool };
}

const startOf = (date) => Number(date.slice(0, 4)) - (date.slice(5) < "04-06" ? 1 : 0);
const label = (start) => `${start}-${String((start + 1) % 100).padStart(2, "0")}`;

/** @returns the report, or null for a year with no trades. @param filled orders: { symbol, name, at, ... } in pounds */
export function taxReport(filled, now, wanted) {
  const trades = filled.map((t) => ({ ...t, date: ukDate.format(t.at) }));
  const today = ukDate.format(now);
  const current = startOf(today);
  const first = Math.min(current, ...trades.map((t) => startOf(t.date)));
  const years = Array.from({ length: current - first + 1 }, (_, i) => label(current - i));
  const year = wanted ?? label(current);
  if (!years.includes(year)) return null;
  const start = Number(year.slice(0, 4));

  const sales = [];
  const buyBacks = [];
  for (const symbol of new Set(trades.map((t) => t.symbol))) {
    const mine = trades.filter((t) => t.symbol === symbol);
    for (const d of capitalGains(mine).disposals) {
      if (startOf(d.date) === start) sales.push({ symbol, name: mine[0].name, ...d });
      const until = addDays(d.date, BUY_BACK_DAYS);
      const fromPool = d.matches.find((m) => m.rule === "POOL");
      if (until >= today && fromPool) buyBacks.push({ symbol, soldOn: d.date, until, quantity: fromPool.quantity });
    }
  }
  sales.sort((a, b) => b.date.localeCompare(a.date) || a.symbol.localeCompare(b.symbol));
  buyBacks.sort((a, b) => a.until.localeCompare(b.until) || a.symbol.localeCompare(b.symbol));

  const gains = sum(sales, (s) => Math.max(0, s.gain));
  const losses = sum(sales, (s) => Math.max(0, -s.gain));
  const net = pence(gains - losses);
  const [allowance, basicRate, higherRate] = RATES[start] ?? [null, null, null];
  const taxable = allowance === null ? null : Math.max(0, pence(net - allowance));
  const due = (rate) => (taxable === null ? null : pence((taxable * rate) / 100));
  return {
    year, years, from: `${start}-04-06`, to: `${start + 1}-04-05`, proceeds: sum(sales, (s) => s.proceeds), gains, losses, net,
    allowance, taxable, basicRate, higherRate, basicTax: due(basicRate), higherTax: due(higherRate), sales, buyBacks, estimatedRates: 0,
  };
}
