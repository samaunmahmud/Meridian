# What do you actually own?

`GET /portfolio/concentration`

## The problem

Counting positions overstates how spread out a portfolio is. Someone who holds a broad index fund
and the three shares they liked enough to buy on their own usually owns those three twice: once
directly, and once inside the fund, which weights by market value and so holds the largest
companies most. The position list says four lines. The money says something else.

This is written up constantly — as the diversification illusion, fund overlap, or false
diversification — and the reason it keeps being written up is that nothing on an ordinary
brokerage screen shows it. The holdings list shows what you bought, not what you own.

Meridian already had a diversification figure, and it does not answer this. That one reads the
price histories of the positions and measures whether they move together. Two price series can
never reveal that one of them *contains* the other: a fund and a share held beside it are partly
the same company, and no amount of correlation will say so. This reads the contents.

## The difficulty, which is the whole feature

Seeing through a fund needs its constituent list, and a published list is nearly always partial.
Providers publish the top ten, or the top fifty; the long tail is licensed, or simply not given.

The tempting thing to do is work with the part that is known and treat the rest as nothing. That
is wrong in one specific direction: it reports a portfolio as **more** spread out than it is. It
is the comforting error rather than the useful one, and a tool whose errors all point towards
"you're fine" is worse than no tool.

So nothing here returns a single number.

- **A company's share is a floor.** "At least 24.7% of your money is NVIDIA." The unseen part of a
  fund could hold more of it; it cannot hold less.
- **The effective number of holdings is an interval.** Its top end is the unseen money spread
  infinitely thinly; its bottom end is all of it landing on the largest name already held. The
  true figure is somewhere inside. The interval narrows as constituents are loaded and collapses
  to a point when every fund held is fully known.
- **Overlap between two funds is a floor**, for the same reason: constituents nobody has loaded
  cannot be seen to match.

A fund with *nothing* loaded is still registered as a fund. This matters more than it sounds. If
it were treated as an ordinary position, a holder of a broad index fund would be told that 90% of
their money sits in a single company called SPY — a tool designed to find hidden concentration
reporting the most diversified thing in the portfolio as the most concentrated. Instead its money
is carried as unattributed and reported on screen as money that cannot be seen into.

## The arithmetic

The effective number of holdings is the reciprocal Herfindahl index, `1 / Σwᵢ²`. Five equal
positions give five. Five positions where one is 90% give about 1.2. It answers "how many separate
companies does this money behave like", which is the question the position count gets mistaken
for.

With `R` of the money unattributed and visible weights `w`:

- `at most  = 1 / Σwᵢ²` — the unseen money spread over infinitely many new names, each contributing
  nothing of its own to the sum of squares. A supremum rather than a reachable value, which is why
  it is phrased as "at most".
- `at least = 1 / (Σwᵢ² − max(w)² + (max(w) + R)²)` — every unseen pound landing on the largest
  name already held. Nothing worse is arithmetically available: moving that money anywhere else
  raises a smaller square.

Cash is left out of the denominator. Cash is not a concentrated bet on anything, and including it
would dilute every weight and flatter the portfolio.

Overlap between two funds is `Σ min(vᵢ, uᵢ)` over the companies both lists name — the figure the
industry quotes.

## How it is known to be right

The bound is the claim this feature makes, so it is tested by trying to break it rather than by
confirming it. Both test suites invent a portfolio with money hidden inside a fund, quote the range
before anything is known, then realise that hidden money many different ways — spread over new
companies, piled onto companies already held, or both — and check the answer never escapes the
range. Half the hidden money lands on names already held, which is the case a naive bound gets
wrong. Fifty thousand realisations in Java, eight thousand in JavaScript, no escapes.

The worked figures in `look-through-example.json` were produced by a third implementation in
Python written from the definitions, so neither the Java nor the JavaScript port marks its own
homework. Both test suites read that one file.

One detail worth recording, because it looked like a bug and was not: CPython's built-in `sum`
compensates for rounding as it accumulates, while both ports add up in a plain loop. On an
invested total of six thousand the two disagree in the sixteenth significant figure. The answer
key is kept at the more accurate value and the ports are allowed the ordinary error of adding
doubles, rather than degrading the reference to match them.

## Loading constituents

Meridian ships none. Constituent lists are licensed data with a publication date, and shipping a
seeded table would mean shipping numbers nobody can source or date. `fund_constituents` carries
`as_of` and `source` on every row, both required, and the reader takes one publication date at a
time: mixing a company's weight from March with another's from September describes a fund that
never existed on any day.

Until the table is filled, the endpoint still answers — it says how much of the portfolio it
cannot see into, and quotes a correspondingly wide range. That is the honest answer, and it is
also the one that tells you what loading the data would buy.

`tickers.is_fund` marks a basket rather than a company. It is deliberately not a third
`AssetType`: a fund trades on an exchange, pays dividends and keeps stock-market hours, so adding
one would have changed polling, the market calendar and the dividend scheduler to buy a single
fact that only the look-through needs.

## What it does not claim

Concentration is not by itself a mistake. A deliberate bet is still a bet, and someone who
knowingly wants a quarter of their money in one company is not doing anything wrong. What this
rules out is holding one by accident.
