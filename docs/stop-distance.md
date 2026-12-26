# Is that stop inside the noise?

Meridian lets you attach a stop to a position and, until now, said nothing at all about whether the
number you typed was sensible.

A stop placed inside the range a share routinely covers in a day is not protection. It is a
near-certain exit at a time nothing has gone wrong: the trade closes, the price carries on where it
was going, and the loss gets put down to bad luck rather than to arithmetic.

## What this is not

Trading education says this constantly, usually as a rule of thumb — *keep your stop at least 1.5×
the Average True Range away*. **That rule of thumb is widely asserted by practitioners and is not
treated here as established.** The sources are trading-education sites rather than peer-reviewed
work, and this feature does not repeat their multiplier as if it were a finding.

What it does instead is answer the question the rule of thumb is standing in for, two different
ways, and show both.

## Two answers

### From a model

Treat the log price as a random walk with no trend. The chance of ever touching a barrier within a
window then has a closed form, by the reflection principle:

```
P = 2 · Φ( −d / (σ√T) )      where d = −log(1 − dropFraction)
```

Exact for that model. And the model is wrong **in a known direction**: real returns have fatter
tails than a normal, so this figure is a **floor**, not an estimate.

No drift is assumed, deliberately. The question is whether ordinary movement reaches the stop, and
putting an expected return into that would decide the question with an assumption nobody can defend
over twenty days.

### From the instrument's own history

How often a fall of that size *actually happened*, counted over every window of that length in the
record. It assumes nothing about the shape of anything. **This is the figure the words are written
from**, and the gap between the two is itself worth reading: a model number well below the
historical one says the tails are doing the work.

## Two things that are easy to get wrong

**Touching is not finishing below.** A stop does not care where the price ends up, only whether it
was ever reached. The two differ by exactly a factor of two — the `2 ·` in the formula above — so
getting it wrong halves every figure. There is a test that pins this.

**The barrier is measured in logs.** A 10% fall is `log(0.9) = −0.1054`, not `−0.10`. Using the
fraction directly overstates every figure, and by more the wider the stop.

**The history reads each day's low, not its close.** A stop is touched intraday. A day that dipped
and recovered is precisely the day a tight stop gets taken out on, and counting closes only would
miss every one of them.

## The Average True Range

Reported alongside, because it is the unit the practitioner literature speaks in and somebody
comparing notes should be able to.

Wilder's True Range is the greatest of today's high−low, the gap up from yesterday's close, and the
gap down from it. **The gaps are the point**: a share that opens five per cent below yesterday has
moved five per cent, whatever its own bar says.

A simple mean of the last fourteen days rather than Wilder's smoothing, because a plain average is
what a reader can check by hand and the difference between the two is far smaller than the thing
being decided.

## How the closed form was verified

Two ways, and the second is the one that tests the *formula* rather than the arithmetic.

**Against SciPy** evaluating the same expression: agrees to the limit of the erf approximation
(~1.5e-7).

**Against a Monte Carlo of the random walk itself**, written in C and run with increasingly fine
sub-steps within each day:

| sub-steps per day | simulated |
| --- | --- |
| 1 | 0.4833 |
| 4 | 0.5240 |
| 16 | 0.5453 |
| 64 | 0.5550 |
| 256 | 0.5615 |
| **closed form** | **0.5663** |

The simulation converges on the closed form **from below**, which is exactly how barrier
discretisation behaves: checking only at step ends misses paths that dipped under the barrier and
came back inside a step. So the formula is the limit the simulation is approaching, rather than a
number that happens to agree with itself.

Continuous monitoring is also the right model here, because a real stop order triggers intraday
rather than at the close.

Other figures:

| Thing | Checked against | Agreement |
| --- | --- | --- |
| Normal CDF | `scipy.stats.norm.cdf`, four points | 1.5e-7 (the approximation's own limit) |
| Sample standard deviation | `numpy.std(ddof=1)` | 12 d.p. |
| Average True Range | hand-worked example in the fixture | 11 d.p. |
| Java against JavaScript | both suites read the same fixture | 12 d.p. |

**A note on test tolerance.** The first run of the JavaScript tests failed on seven cases, because
`toBeCloseTo(x, 7)` means 5e-8 — tighter than the erf approximation's own 1.5e-7 error. The tests
now hold six places. A test demanding more precision than the method has is a test that fails for
being right, and loosening it was the correct fix rather than a concession.

## What it refuses to say

It does not tell anybody where to put a stop. **A stop that is often touched may be exactly where it
should be** if being wrong early is what you are paying for — that is a legitimate strategy and this
panel has no opinion on it.

What it rules out is a stop that gets taken out by a quiet week.

## Where it is

| Part | Where |
| --- | --- |
| The arithmetic, with no Spring, database or network in it | `service/stops/StopDistance.java` |
| The same arithmetic in the browser demo | `demo/stops.js` |
| Gathering the open orders, bars and prices | `service/StopCheckService.java` |
| `GET /api/portfolio/stops?days=20` | `controller/PortfolioController.java` |
| The panel | `components/StopCheckPanel.jsx` |

## What it cannot do

- It knows nothing about the company. A stop that looks safe on the record is not safe the day
  before an earnings release.
- Volatility is measured over the whole record, so it lags a change in regime. A share that has just
  started moving twice as much will look calmer than it is.
- It assumes the stop fills at the stop price. A gap through it fills lower, and nothing here models
  that.
- The historical windows overlap, so they are not independent observations. The count is a fair
  summary of the record; it is not a sample from which an interval could honestly be quoted, and
  none is.
- It says nothing about position size, which is the other half of what a stop is for.

### Sources

Practitioner write-ups rather than peer-reviewed research, and treated as motivation rather than
evidence:

- Trading-education material on ATR-based stop placement and on premature stop-outs during normal
  volatility
- Claims from trading-analytics vendors that premature stop-outs rank among the commonest drains on
  retail performance

The maths in this feature does not rest on any of them. It rests on the reflection principle and on
the instrument's own price record.
