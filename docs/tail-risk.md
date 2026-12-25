# On a bad day: what the tail figures mean

Volatility says how far the portfolio moves on an ordinary day. It says nothing about the shape of the worst days, and
that is usually what people actually want to know. This page explains the figures the risk panel shows under **On a bad
day**, where each one comes from, and what it cannot tell you. The code is
[`TailRisk.java`](../meridian-backend/src/main/java/com/meridian/backend/service/TailRisk.java), with the same
arithmetic in [`tailRisk.js`](../meridian-frontend/src/demo/tailRisk.js) for the browser demo.

## The two figures

**Value at Risk (VaR)** is where the bad days start. At the 2.5% tail it is the loss that the worst one day in forty
begins at: "on 2.5% of days, the portfolio fell at least this far". It is worked out by sorting the daily returns and
reading off the 2.5% point.

**Expected Shortfall (ES)** is the average loss *once you are in* those days. It is the mean of the worst
`floor(n × 2.5%)` days, which is equation 9 of Acerbi and Szekely (2014).

The difference matters because VaR says nothing about how far past itself a loss can go. Two portfolios can have the
same VaR while one of them, on its bad days, loses twice as much as the other. That is why the Basel market-risk
framework moved its internal-models approach from VaR at 99% to Expected Shortfall at 97.5%
([BCBS, MAR33](https://www.bis.org/basel_framework/chapter/MAR/33.htm)). The UK's own version of those rules, Basel 3.1,
is due to start on 1 January 2027, with the internal-model approach a year later on 1 January 2028
([Bank of England, 15 July 2025](https://www.bankofengland.co.uk/news/2025/july/boe-announces-measures-to-promote-banking-resilience)).
Meridian is a paper-trading app and not a bank, so none of those rules apply to it; the 97.5% tail is borrowed because
it is the level the industry now reports.

Both figures are shown twice:

- **Measured**, from the days that actually happened.
- **As a bell curve would have them**, from a normal distribution with the same average and spread.

Real returns have fatter tails than a bell curve, so the measured shortfall is usually the deeper of the two, and the
gap between them is that fat tail as a number. On the committed worked example the measured shortfall is 3.90% against
the curve's 2.94%: the curve is a third too kind.

**Ten days.** The panel also scales one day to ten by multiplying by `sqrt(10)`, which is the Basel convention. It
assumes each day is independent of the last and that all days have the same spread. A crisis is exactly when both
assumptions fail, which is why the figure is labelled as an assumption rather than a forecast.

## Is the figure honest?

A risk number nobody has tested is decoration, so the panel tests it. Each of the last days is forecast from the 250
days before it only, and then checked against what that day actually did; no forecast has seen the day it is judged on.
Three published tests then ask three different questions.

| Test | Question | Rejects when |
|---|---|---|
| Kupiec (1995), proportion of failures | Were there about as many breaches as 2.5% of days? | The likelihood-ratio statistic is over 3.84 (chi-squared, one degree of freedom, 5%) |
| Christoffersen (1998), independence | Did a breach make the next day likelier to breach? | Same threshold, against a first-order Markov alternative |
| Acerbi and Szekely (2014), Z2 | On the days it was wrong, were the losses as deep as Expected Shortfall claimed? | Z2 is below −0.70, the 5% level the paper publishes |

Zero is a perfect Z2; a negative value means the forecast was too small. Too *few* breaches fails Kupiec's test as
well as too many: a figure that is never breached is simply too big, and a portfolio that looks safer than it is costs
its owner the returns it could have had.

## What it cannot tell you

- It is **historical**. It can only show losses of a size your own recorded history already contains. A kind of day that
  has not happened yet is invisible to it.
- It assumes today's holdings are **representative of the whole window**. A portfolio rebuilt last week is being judged
  on the daily returns of the one before it.
- **Deposits and withdrawals are left out**, the same as every other figure in the risk panel; it runs on time-weighted
  growth, so paying money in is not a good day.
- The backtest needs **310 days of returns** (250 to forecast from, 60 to judge on). Below that, the panel says the
  figure is untested rather than implying it passed.

## Checking the arithmetic

Risk maths is easy to get subtly wrong and hard to eyeball, so none of these figures is trusted on the strength of the
code that produces them. [`tools/tail_risk_reference.py`](../tools/tail_risk_reference.py) works every figure out again
in numpy and scipy, straight from the definitions above, over the 600-day worked example in
[`docs/tail/returns.csv`](tail/returns.csv), and writes the answers to `docs/tail/expected.properties`. The Java tests
and the browser demo's tests both assert those numbers to about fifteen significant figures, and CI reruns the script on
every push. Three implementations, one worked example, and arithmetic that none of them produced.

```sh
pip install numpy scipy
python3 tools/tail_risk_reference.py --check   # what CI runs
python3 tools/tail_risk_reference.py --write   # only after a deliberate change
```

## Sources

- Basel Committee on Banking Supervision, [MAR33, Internal models approach: backtesting and P&L attribution](https://www.bis.org/basel_framework/chapter/MAR/33.htm)
- Bank of England, [Measures to promote banking resilience](https://www.bankofengland.co.uk/news/2025/july/boe-announces-measures-to-promote-banking-resilience), 15 July 2025, for the UK dates
- P. Kupiec, "Techniques for verifying the accuracy of risk measurement models", *Journal of Derivatives* 3(2), 1995
- P. Christoffersen, "Evaluating interval forecasts", *International Economic Review* 39(4), 1998
- C. Acerbi and B. Szekely, ["Back-testing expected shortfall"](https://www.msci.com/documents/1296102/1636401/risk1214msci.pdf), *Risk*, December 2014, for Expected Shortfall as the mean of the worst `floor(nα)` days (eq. 9), the Z2 statistic (eq. 6) and its published 5% level
