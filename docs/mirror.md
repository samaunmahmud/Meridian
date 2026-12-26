# How you trade

Meridian shows a profit and loss. So does every other paper-trading platform, and that is the
complaint made about all of them: they report the score and miss the behaviour. Somebody practises
for three months, learns what a week would have taught them, and carries the same habits into a
real account.

The honest limit of a simulator is that it cannot make a loss hurt, and the habits below are the
ones that get worse when it does. That sentence is printed on the report every time, not left in
this file. But there is one thing a paper platform can do that a real broker will not do for you:
keep every decision you made and hand it back as evidence.

So this measures the habit the literature has pinned down most precisely — the **disposition
effect**: selling winners early and holding losers long. Shefrin and Statman named it in 1985;
Odean measured it across 10,000 brokerage accounts in 1998.

## The ratio, by Odean's method

Counting the trades that happened would say nothing. A trader who sold three winners and no losers
might have had no losers to sell. The question is what was taken **out of what was there to take**.

So on every day the trader sold something:

- each position **sold** is a realised gain or a realised loss;
- each position **kept** is a paper gain or a paper loss, at that day's close.

```
PGR = realised gains  / (realised gains  + paper gains)
PLR = realised losses / (realised losses + paper losses)
ratio = PGR / PLR
```

Above 1 is the disposition effect. Odean's 10,000 accounts came to **1.51**, and the report says so
next to the user's own number — a trader should know whether he is unusual or ordinary.

Days with no sale are skipped. On those days the trader was not choosing what to realise, and
counting their paper positions would bury a handful of real decisions under thousands of
observations.

Selling exactly at cost is neither a gain nor a loss. A position with no price that day is left out
entirely: counting it as a paper gain would flatter the trader, as a paper loss would damn him, and
the truth is that we do not know.

## The other three

**Hold times.** Lots matched oldest first, then the median hold of winners against losers. The same
bias from the other side, and the one a trader can feel.

**What happened next.** The winners sold against the losers kept, over the 63 trading days after.
This is the part that turns a habit into a cost. Odean found the sold winners went on to beat the
market by 2.35% while the kept losers trailed it by 1.06%.

**How much was traded.** Turnover as a yearly rate, and what the first basket bought would be worth
left completely alone. Trading frequency is the strongest single predictor of underperformance in
the literature.

## Every claim carries a test

A behaviour report without one is a horoscope. Told he realises gains 1.6 times as readily as
losses, a trader will believe it — and a ratio built on four gains and three losses will happily
read 1.8.

| Claim | Test | Why that one |
| --- | --- | --- |
| PGR against PLR | two-proportion z-test, pooled | two rates out of two different denominators |
| winner holds against loser holds | Mann-Whitney U | hold times are badly skewed — a few positions held for months beside many held for hours — so a t-test there is a test of the outliers |

Both use SciPy's conventions, including the tie correction and the half-unit continuity correction
on Mann-Whitney. The continuity correction is not cosmetic: leaving it out moved a p-value from
0.027 to 0.020 on one small sample, which is the difference between reporting a finding and not.

The p-values go through an Abramowitz and Stegun 7.1.26 error function, whose absolute error is
about 1.5e-7. That is why the tests compare to that tolerance rather than the last decimal place,
and why no p-value here is quoted to more figures than it has earned.

## What it refuses to say

| Situation | What happens |
| --- | --- |
| Fewer than 10 closed positions | no verdict at all |
| Fewer than 5 selling days, or no gains or no losses available | no ratio |
| Fewer than 3 winners or 3 losers | no hold-time comparison |
| Not 63 days of history after a sale | that sale is left out of the follow-up |
| A test that did not clear p < 0.05 | the number is shown and labelled as possibly chance |
| A trader with no bias | told he has none |

That last row matters most. A report that finds a problem in everyone is worthless, and there is a
test asserting that a randomly-trading account comes back clean.

## Checked against

Three implementations agree on the same trade log: the Java engine, a Python reference using
statsmodels and SciPy, and the JavaScript port the browser demo runs. The log and every expected
figure live in `meridian-backend/src/test/resources/trading-mirror-example.json`, which both the
backend test and the frontend test read, so the ports cannot drift.

The trader in that log was given a deliberate bias: on any day a position is up, an 18% chance of
selling it; when down, 4%.

| | Java | Python | JavaScript |
| --- | --- | --- | --- |
| PGR | 38/56 = 0.6785714286 | identical | identical |
| PLR | 10/58 = 0.1724137931 | identical | identical |
| ratio | 3.9357142857 | identical | identical |
| z | 5.47209517 | 5.47209517 | identical |
| median winner / loser hours | 144.0 / 240.0 | identical | identical |
| Mann-Whitney U | 358.5 | 358.5 | identical |
| turnover | 1.7736593097 | identical | identical |
| first basket held | 0.3595506872 | identical | identical |

## Sources

- Shefrin and Statman, *The Disposition to Sell Winners Too Early and Ride Losers Too Long* (1985).
- Odean, *Are Investors Reluctant to Realize Their Losses?* (Journal of Finance, 1998) — the
  PGR/PLR method, the 1.51 ratio, and what the sold winners did next.
- Barber and Odean, *Trading Is Hazardous to Your Wealth* (2000) — trading frequency against
  returns.
