# What your money earned

Meridian already told you how your *investments* did. It did not tell you what your *money*
earned. Those are different numbers, and only one of them is the one you were asking for.

## The two numbers

**Time-weighted return** is what a fund or an index reports. It deliberately strips out the effect
of money arriving and leaving — it has to, because a fund manager cannot be judged on when their
clients choose to deposit. Chain the growth of each sub-period together and the cash flows fall
out of the arithmetic.

**Money-weighted return** is the rate at which *your capital* actually compounded. Every
contribution counts on the day you made it. It is what a spreadsheet's `XIRR` gives you, and it is
the number behind "what did I actually make on this".

A worked case, to show they are not the same thing:

> You put £10,000 in. It doubles. You then put £1,000,000 in, and the market falls 10%.
>
> The investments did fine: up 100%, then down 10%. The time-weighted return is +80%.
>
> Your money did badly: almost all of it arrived in time to catch the fall.

Both numbers are correct. They answer different questions.

## Why most screens mislead you

Funds and indices report time-weighted. Brokerages mostly report some form of money-weighted, or
something ad-hoc. So the near-universal comparison — the app's return number next to the S&P's —
is apples to oranges, and nobody tells you.

Meridian's benchmark chart does not make that mistake: it has always been time-weighted on both
sides. This page is about the other half, which was missing entirely.

## What this does not claim

**The gap between the two numbers is not a measure of your timing**, and nothing in this feature
labels it as one.

That inference is the most common error in the whole subject. Somebody who pays in the same amount
every month, and makes no decisions whatsoever, will *still* show a money-weighted return that
differs from the time-weighted one — purely because of when the money happened to arrive relative
to what the market then did. There is no decision in that. There is nothing to be graded on.

This is why the widely quoted "behaviour gap" figures are contested. The criticism, made by Wade
Pfau, Michael Edesess and Michael Kitces among others, is that the methodology scores plain
dollar-cost averaging as mistiming. The headline figure has also swung from 848 basis points in
2024 to 72 in 2025, which is not what a stable measure of investor skill looks like. Morningstar's
independent dollar-weighted work still finds a real gap, of the order of one to two points a year,
so something is there — but it is much smaller than the number usually quoted, and it is not what
a single portfolio's TWR-minus-MWR tells you.

So Meridian puts the two numbers side by side with the question each one answers printed
underneath, and says in as many words that their difference is not a score.

## The comparison that does mean something

**Your exact cash flows, on your exact days, bought into the benchmark instead.**

Holding the timing of contributions identical is the entire point. That timing is neither a skill
nor a mistake, so cancelling it out on both sides leaves only the part that *is* a decision: what
you bought, and when you traded it. This is the like-for-like version the critiques say was
missing.

Both sides are then money-weighted, and comparing them is legitimate.

Two rules in that counterfactual:

- A withdrawal larger than the counterfactual holds **sells down to nothing rather than shorting
  the index**. You took out money your own portfolio had; a benchmark left owing units is not
  something anybody could have done.
- A contribution older than the price record is **counted as missed, on both sides**, rather than
  invested at an invented price.

## How the rate is found

Bisection on a bracketed sign change, not Newton's method. Newton is faster and can run away on
these equations; a wrong rate here is worse than a slow one. 200 bisections over `[-0.999999, 100]`
resolves to far beyond the precision anybody displays.

Things this deliberately refuses to do:

| Situation | What it returns |
| --- | --- |
| Nothing ever paid in | No rate. There is none. |
| Portfolio wiped out entirely | No rate. −100% sits outside the searched range and is not approximated. |
| Everything on a single day | No rate. There is no length of time for one to apply over. |
| Account younger than 30 days | No rate. Annualising a fortnight is arithmetic, not information. |
| Cash flows that change sign more than once | The rate, **flagged as possibly not the only one**. |

That last one matters. Pay in, withdraw, then pay in again, and the polynomial can have several
positive roots. The figure shown solves the equation; the response says it may not be the only
number that does.

**What was made is always reported**, even when no rate can be. `takenOut + nowWorth − paidIn` is
arithmetic and cannot fail.

## The opening cash

Every Meridian account opens with $10,000 and no transaction records it. To anything asking what
the money earned, that is the **first contribution**, dated to the day the account was opened.
Leaving it out would say the investor turned nothing into something.

## Modified Dietz

Included for one reason: several brokerages report it, sometimes labelled as a time-weighted
return when it is really a linear approximation of the money-weighted one. Somebody comparing
Meridian's figure with their broker's should be able to see where the difference comes from.

## Checking the maths

Every figure was checked against an independent implementation, never against itself:

| Thing | Checked against | Agreement |
| --- | --- | --- |
| XIRR | scipy `brentq` over a present-value function written from the definition | 12 d.p. |
| The five-year case | its closed form, `1.5^(365/1827) − 1` | 12 d.p. |
| The matched counterfactual | a Python implementation written from the definition | 12 d.p. |
| Java against JavaScript | both suites read the same fixture | 12 d.p. |

Worked values, in `real-return-example.json`, which both `ReturnsFixtureTest.java` and
`realReturn.test.js` read so the two ports cannot drift:

- £10,000 → £15,000 over five years: `0.084375504980`
- 36 monthly payments of £500 → £21,000: `0.102320549704`
- deposit, withdrawal, deposit: `0.067796647661` (flagged not unique)
- a loss: `−0.225403330759`
- matched counterfactual: `79.707132302297` units, `15941.426460459474`, `0.300046155875`
- Modified Dietz: `0.188947845218`

## Where it is

| Part | Where |
| --- | --- |
| The arithmetic, with no Spring, database or network in it | `service/performance/Returns.java` |
| The same arithmetic in the browser demo | `demo/realReturn.js` |
| Gathering the cash flows and the prices | `service/performance/RealReturnService.java` |
| `GET /api/portfolio/real-return?symbol=SPY` | `controller/PortfolioController.java` |
| The panel | `components/RealReturnPanel.jsx` |

## What it does not do

- It is a **paper-trading account**. The prices are real and the fills are modelled, so these
  figures measure the decisions, not money that was ever at risk.
- The counterfactual assumes you could have bought fractional units of the benchmark at the
  closing price, with no commission. Your own side pays Meridian's modelled commission, so the
  comparison is very slightly flattering to the index.
- It compares against **one** benchmark at a time, chosen by you. A portfolio that was never meant
  to track the S&P will look bad against the S&P, and that is not by itself a criticism of it.
- Tax is not in any of these figures.

### Sources

These shaped the design, and are secondary write-ups rather than the primary studies, which were
not consulted:

- DALBAR's QAIB figures as reported in press coverage of the 2025 and 2026 editions
- Advisor Perspectives' and Kitces' write-ups of the Pfau and Edesess critiques of that methodology
- Morningstar's "Mind the Gap" as summarised in secondary coverage
- Brokerages' own help pages on which return they display
