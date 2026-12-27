// Reads a price history out of whatever a broker or a data site exported: finds the date and the close, and refuses
// rather than guesses when a file could be read two ways.

const MAX_ROWS = 5000;

/** One line's cells. Quotes matter because "1,234.50" is one number, not two. */
function cells(line, separator) {
  const found = [];
  let cell = "";
  let quoted = false;
  for (const char of line) {
    if (char === '"') quoted = !quoted;
    else if (char === separator && !quoted) {
      found.push(cell.trim());
      cell = "";
    } else cell += char;
  }
  return [...found, cell.trim()];
}

const real = (year, month, day) => {
  const iso = `${year}-${String(month).padStart(2, "0")}-${String(day).padStart(2, "0")}`;
  const parsed = new Date(iso);
  // "2025-02-30" parses to a day in March, so it has to come back out as it went in.
  return !Number.isNaN(parsed.getTime()) && parsed.toISOString().slice(0, 10) === iso ? iso : null;
};

/** 03/04 is March or April. A few weeks of rows settle it, because one of the two numbers goes past 12. */
function slashOrder(dates) {
  const pairs = dates.map((d) => d.match(/^(\d{1,2})[/.-](\d{1,2})[/.-]\d{4}/)).filter(Boolean);
  if (pairs.length === 0) return null;
  const dayFirst = pairs.some((p) => Number(p[1]) > 12);
  const monthFirst = pairs.some((p) => Number(p[2]) > 12);
  if (dayFirst === monthFirst) throw new Error("The dates in this file could be read two ways. Save them as YYYY-MM-DD and try again.");
  return dayFirst ? "day" : "month";
}

function readDate(text, order) {
  const iso = text.match(/^(\d{4})[-/](\d{1,2})[-/](\d{1,2})/);
  if (iso) return real(iso[1], iso[2], iso[3]);
  const slashed = order && text.match(/^(\d{1,2})[/.-](\d{1,2})[/.-](\d{4})/);
  if (!slashed) return null;
  return order === "day" ? real(slashed[3], slashed[2], slashed[1]) : real(slashed[3], slashed[1], slashed[2]);
}

/**
 * @returns { prices: [{ date, close }] oldest first, column: the heading the prices came from, skipped: rows without a price }
 * Throws an Error whose message can be shown to the person who chose the file.
 */
export function readPriceFile(text) {
  const lines = text.replace(/^\uFEFF/, "").split(/\r?\n/).filter((line) => line.trim());
  const separator = [",", ";", "\t"].sort((a, b) => (lines[0] ?? "").split(b).length - (lines[0] ?? "").split(a).length)[0];
  const headings = cells(lines[0] ?? "", separator).map((h) => h.toLowerCase());
  const dateAt = headings.findIndex((h) => /^(date|day|time|timestamp)\b/.test(h));
  // The adjusted close first: without it, a share split looks like a crash.
  const closeAt = [/^adj/, /^close/, /^(price|last)/].map((name) => headings.findIndex((h) => name.test(h))).find((at) => at >= 0) ?? -1;
  if (dateAt < 0 || closeAt < 0) throw new Error("The first row needs a column called Date and one called Close.");

  const rows = lines.slice(1).map((line) => cells(line, separator));
  const order = slashOrder(rows.map((row) => row[dateAt] ?? ""));
  const prices = [];
  let skipped = 0;
  for (const row of rows) {
    const date = readDate(row[dateAt] ?? "", order);
    const close = Number((row[closeAt] ?? "").replace(/[$£€,\s]/g, "") || NaN);
    if (date && close > 0 && Number.isFinite(close)) prices.push({ date, close });
    else skipped++;
  }
  if (prices.length === 0) throw new Error("No row in this file has both a date and a price.");
  prices.sort((a, b) => (a.date < b.date ? -1 : a.date > b.date ? 1 : 0));
  const twice = prices.find((p, i) => i > 0 && p.date === prices[i - 1].date);
  if (twice) throw new Error(`${twice.date} is in this file more than once. The lab needs one price for each day of one share.`);
  return { prices: prices.slice(-MAX_ROWS), column: cells(lines[0], separator)[closeAt], skipped };
}
