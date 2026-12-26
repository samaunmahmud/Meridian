// What a portfolio actually owns, once the funds in it are opened up.
//
// A port of the backend's service/concentration/LookThrough.java, kept honest by the same worked
// example: meridian-backend/src/test/resources/look-through-example.json, which the test here
// reads. The answers in that file came from a third implementation in Python written from the
// definitions, so no port is marking its own homework.
//
// Different question from diversification.js. That one asks whether the holdings move together,
// reading their price histories. This one asks what they are: it can see that a fund and a share
// held beside it are partly the same company, which no amount of looking at two price series will
// tell you.
//
// Published constituent lists are partial — the top ten, not the tail — so nothing here returns a
// single number. A company's share is a floor, and the effective number of holdings is a range
// whose ends meet only when a fund is fully known.

/** How much of a fund its known constituents account for, never more than all of it. */
export const covered = (fund) =>
  Math.min(1, Math.max(0, (fund ?? []).reduce((total, c) => total + c.weight, 0)));

/**
 * The weight two funds are known to share: for each company, the smaller of the two weights.
 * A floor, because constituents nobody has loaded cannot be seen to match.
 */
export function shared(one, other) {
  const weights = new Map();
  for (const c of one ?? []) weights.set(c.symbol, (weights.get(c.symbol) ?? 0) + c.weight);
  let total = 0;
  for (const c of other ?? []) {
    const mine = weights.get(c.symbol);
    if (mine !== undefined) total += Math.min(mine, c.weight);
  }
  return total;
}

/**
 * @param positions [{ symbol, value }], cash excluded
 * @param funds     { [symbol]: [{ symbol, weight }] } — an empty list means a fund nobody has
 *                  loaded, which is not the same as not a fund
 */
export function lookThrough(positions, funds = {}) {
  let invested = 0;
  for (const p of positions) invested += Math.max(0, p.value);
  if (!(invested > 0)) {
    return { invested: 0, seenThrough: 0, unattributed: 0, exposures: [], holdings: { atLeast: 0, atMost: 0, certain: true }, overlaps: [] };
  }

  const money = new Map(); // symbol -> { direct, inside }
  const at = (symbol) => {
    if (!money.has(symbol)) money.set(symbol, { direct: 0, inside: 0 });
    return money.get(symbol);
  };
  let unseen = 0;
  for (const p of positions) {
    const value = Math.max(0, p.value);
    if (value === 0) continue;
    const fund = funds[p.symbol];
    if (!fund) {
      at(p.symbol).direct += value;
      continue;
    }
    for (const c of fund) at(c.symbol).inside += value * c.weight;
    unseen += value * (1 - covered(fund));
  }

  const exposures = [];
  for (const [symbol, { direct, inside }] of money) {
    const total = direct + inside;
    if (total <= 0) continue;
    const through = direct > 0 && inside > 0 ? "BOTH" : direct > 0 ? "DIRECTLY" : "A_FUND";
    exposures.push({ symbol, through, share: total / invested, value: total, direct, inside });
  }
  exposures.sort((a, b) => b.share - a.share || a.symbol.localeCompare(b.symbol));

  const unattributed = unseen / invested;
  let seenThrough = 0;
  let sumOfSquares = 0;
  let largest = 0;
  for (const e of exposures) {
    seenThrough += e.share;
    sumOfSquares += e.share * e.share;
    largest = Math.max(largest, e.share);
  }
  // The unseen money spread infinitely thinly adds nothing of its own to the sum of squares: a
  // supremum, which is why it is called "at most" rather than quoted as a value.
  const atMost = sumOfSquares > 0 ? 1 / sumOfSquares : 1;
  // All of it landing on the largest name already held. Nothing worse is arithmetically available.
  const worst = sumOfSquares - largest * largest + (largest + unattributed) ** 2;
  const atLeast = worst > 0 ? 1 / worst : 1;

  const held = [];
  for (const p of positions) {
    if (funds[p.symbol] && p.value > 0 && !held.includes(p.symbol)) held.push(p.symbol);
  }
  const overlaps = [];
  for (let i = 0; i < held.length; i++) {
    for (let j = i + 1; j < held.length; j++) {
      const value = shared(funds[held[i]], funds[held[j]]);
      if (value > 0) overlaps.push({ one: held[i], other: held[j], atLeastShared: value });
    }
  }
  overlaps.sort((a, b) => b.atLeastShared - a.atLeastShared);

  return {
    invested,
    seenThrough,
    unattributed,
    exposures,
    holdings: {
      atLeast: Math.min(atLeast, atMost),
      atMost: Math.max(atLeast, atMost),
      certain: Math.abs(atMost - atLeast) < 1e-9,
    },
    overlaps,
  };
}
