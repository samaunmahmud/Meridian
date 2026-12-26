# The strategy lab: would it have worked, or did you just try enough times?

A backtest runs a trading rule over past prices to see what it would have made. Try fifty rules and show the best, and it
will look good. It will look good on prices that contain nothing at all, because the best of fifty is chosen for looking
good. The lab runs the search, shows the winner, and then asks whether luck would have found one just as good.

## The problem is documented

- Wiecki, Campbell, Lent and Stauth compared 888 strategies from the Quantopian platform with what each did afterwards.
  The backtest's Sharpe ratio said almost nothing about the later one (R² below 0.025), and the more a strategy had been
  backtested, the bigger the disappointment
  ([summary at Quantpedia](https://quantpedia.com/quantopians-academic-paper-about-in-vs-out-of-sample-performance-of-trading-alg/)).
- Bailey, Borwein, López de Prado and Zhu defined the *probability of backtest overfitting* and gave a way to measure it
  ([The Probability of Backtest Overfitting](https://papers.ssrn.com/abstract=2326253), Journal of Computational Finance).

## What it tries

Four ordinary ideas at their ordinary settings, 55 rules in all. A rule either owns the share or sits in cash.

| Idea | Rule | Settings |
|---|---|---|
| Follow the trend | Own it while its short average is above its long one | 5 to 50 days against 50 to 200: 23 pairs |
| Momentum | Own it while it is higher than some days ago | 10 to 200 days: 8 |
| Buy the dip | Buy when it is far below its average, sell when it is back | 10 to 60 days, 1 to 2 standard deviations: 12 |
| Breakout | Buy on a new high, sell on a new low | 10 to 100 days in, 5 to 20 out: 12 |

A rule decides at a day's close from that close and earlier ones, and earns the *next* day's move. Each buy or sell is
charged Meridian's own 0.25% unless you change it. Every rule is scored over the same days, starting once the slowest has
warmed up.

## The three questions

**1. Could luck do this?** Put the days in a random order. Every move the share made is still there, along with its drift
and its worst days, but any pattern in *when* they came is gone. Run the whole search again, 499 times. The p-value is
`(1 + shuffles at least as good) / 500`. The verdict is read from this figure alone, against 5%.

**2. Does the past winner keep winning?** Cut the days into 16 blocks. For each of the 12,870 ways to choose eight of
them, find the best rule there and see where it ranks on the other eight. The share of times it lands in the lower half is
the probability of backtest overfitting.

**3. What happened next?** The winner of the first 70% of the days, followed through the 30% it was not picked on. This
is only one split, so it is a picture and not a test.

### Why the overfitting figure does not decide the verdict

It can be high when nothing is wrong. In the second worked example there is a real pattern that nearly every rule finds.
The winner lands in the lower half 75% of the time and loses money 1% of the time: the rules are all good, so which came
first is a toss-up. The paper gives the same warning. The screen says this in words when it happens.

### Why shuffling, and not the deflated Sharpe ratio

The [deflated Sharpe ratio](https://papers.ssrn.com/abstract=2460551) corrects for the number of *independent* tries. A
20-day and a 21-day average are not independent, so that number has to be estimated. Shuffling reruns the same rules, so
their likeness is accounted for by being run.

## Trying again raises the bar

Running different searches on the same prices until one passes is the same mistake one level up. The second search is held
to 5% ÷ 2, the fourth to 5% ÷ 4 (Bonferroni's correction). The shuffles use a fixed seed, so asking the same thing twice
gives the same answer and is not counted. After 25 searches the bar is below the smallest p-value 499 shuffles can give,
so nothing passes any more.

## How it was checked

| Claim | Checked by |
|---|---|
| The arithmetic is right | [`tools/strategy_lab_reference.py`](../tools/strategy_lab_reference.py) works every figure out again in numpy, the slow way, and writes [the example](../meridian-backend/src/test/resources/strategy-lab-example.json) that the Java and the JavaScript are both held to, to nine decimal places. CI reruns it. |
| No rule reads the future | Random prices are cut short at random points. If any past answer changed, a rule was looking ahead. |
| The 5% test is fooled 5% of the time | Counted, below. |
| It can find a real pattern | A slow tide is hidden under noise, and the lab has to find it. |

The last two were measured on made-up prices with all 55 rules at 0.25% a trade:

| 400 markets of each kind | Got past the 5% test | Best rule made money |
|---|---|---|
| The lab's own patternless market (1,260 days) | 22 (5.5%) | 362 |
| Independent days, no drift (900 days) | 22 (5.5%) | 373 |
| Independent days, strong upward drift (900 days) | 22 (5.5%) | 398 |
| Calm and stormy stretches, no drift (900 days) | 18 (4.5%) | 367 |

With 400 markets, anything from about 3% to 7% is consistent with 5%. The right-hand column is the reason the lab exists:
**on prices with nothing in them, the best rule made money after costs in 362 markets out of 400.**

The page opens on market 19. Its best Sharpe ratio is 0.54 and the middle one of the 400 was 0.52, so the first thing
anyone sees is an ordinary amount of luck. Now and then "Make a new market" will produce a false alarm. That is what a 5%
test means, and the screen says so.

## What it refuses to do

- **Judge fewer than 480 days** after warm-up. That is 30 days in each of the 16 blocks.
- **Guess at a date.** A file where 03/04 could be March or April is refused.
- **Stay quiet about bad prices.** A day that falls 45% or rises 90% is pointed out as a likely unadjusted split, and gaps
  of more than a week are counted.

## What it cannot tell you

- Whether a rule will work from here. A real pattern can stop the day after it is found.
- What you tried before you came. Only searches made since the page was opened are counted.
- *Why* the order mattered. The test asks whether the days could have come in any order. Real shares have calm and stormy
  stretches, so they could not quite, and a rule that avoids storms can pass without predicting direction.
- What dividends, interest on idle cash, taxes or a gap between the close and your fill would do.
- Anything about short selling, position sizes or several shares at once. The rules own one share or nothing.

## Where it is

| Part | Where |
|---|---|
| The rules, with no Spring, database or network | `service/lab/Rule.java` |
| The search and the three questions | `service/lab/StrategyLab.java` |
| Random numbers that three languages reproduce exactly | `service/lab/Dice.java` |
| Finding and checking the prices; at most two searches run at once | `service/StrategyLabService.java` |
| `POST /api/lab/search` | `controller/LabController.java` |
| The same arithmetic in the browser demo | `demo/strategyLab.js` |
| Reading a CSV file | `lib/priceFile.js` |
| The screen, and its sentences | `components/StrategyLab.jsx`, `lib/labWords.js` |
