#!/usr/bin/env python3
"""An independent check on the strategy lab.

`StrategyLab.java` and the browser demo's `strategyLab.js` both backtest a grid of trading rules and then ask whether
the best of them was luck. This works the same answers out a second time in numpy, from the definitions rather than
from the Java, and writes the worked example that both test suites assert.

    python3 tools/strategy_lab_reference.py --check    compare with the committed example (what CI runs)
    python3 tools/strategy_lab_reference.py --write    rewrite it after a deliberate change

It is written the slow and obvious way wherever the Java takes a shortcut, because a shared shortcut could hide a
shared mistake:
  - the Java adds up block totals for the overfitting figure; this glues the actual days together 12,870 times;
  - the Java slides its averages and extremes along; this looks at every window whole;
  - the Java keeps running sums for a Sharpe ratio; this calls numpy's mean and std.

Definitions used:
  Probability of backtest overfitting: D. Bailey, J. Borwein, M. Lopez de Prado and Q. J. Zhu, "The Probability of
      Backtest Overfitting", Journal of Computational Finance 20(4), 2017. Sixteen blocks, every choice of eight,
      relative rank r / (N + 1), overfitted when the logit of that rank is at or below zero.
  Permutation p-value: (1 + number of shuffles at least as good) / (1 + number of shuffles).
  Random numbers: G. Marsaglia, "Xorshift RNGs", Journal of Statistical Software 8(14), 2003, triple 13, 17, 5.
"""
import argparse
import itertools
import json
import math
import pathlib
import sys

import numpy as np
from numpy.lib.stride_tricks import sliding_window_view

HERE = pathlib.Path(__file__).resolve().parent.parent
EXAMPLE = HERE / "meridian-backend/src/test/resources/strategy-lab-example.json"
SHUFFLES = 499
SHUFFLE_SEED = 20261226
BLOCKS = 16
MASK = 0xFFFFFFFF


class Dice:
    def __init__(self, seed):
        self.state = (seed * 0x9E3779B1) & MASK or 0x9E3779B1
        for _ in range(8):
            self.next()

    def next(self):
        x = self.state
        x ^= (x << 13) & MASK
        x ^= x >> 17
        x ^= (x << 5) & MASK
        self.state = x
        return x / 2 ** 32

    def normal(self):
        radius = math.sqrt(-2 * math.log(self.next()))
        return radius * math.cos(2 * math.pi * self.next())

    def shuffle(self, values):
        for i in range(len(values) - 1, 0, -1):
            j = int(self.next() * (i + 1))
            values[i], values[j] = values[j], values[i]


def patternless(seed, days, move):
    dice, closes = Dice(seed), [100.0]
    while len(closes) < days:
        closes.append(closes[-1] * (1 + move * dice.normal()))
    return closes


def grid(families):
    everything = {
        "TREND": [(f, s, 0) for s in (50, 100, 150, 200) for f in (5, 10, 15, 20, 30, 50) if f < s],
        "MOMENTUM": [(n, 0, 0) for n in (10, 20, 40, 60, 90, 120, 150, 200)],
        "REVERSION": [(n, 0, z) for n in (10, 20, 40, 60) for z in (1, 1.5, 2)],
        "BREAKOUT": [(h, l, 0) for h in (10, 20, 40, 60, 100) for l in (5, 10, 20) if l < h],
    }
    return [(family, *settings) for family in everything if family in families for settings in everything[family]]


def warm_up(rule):
    family, first, second, _ = rule
    return {"TREND": second - 1, "REVERSION": first - 1, "MOMENTUM": first, "BREAKOUT": first}[family]


def held(enter, leave, start):
    """Own from an entry until an exit, reading the days in order."""
    own, owning = np.zeros(len(enter), bool), False
    for t in range(start, len(enter)):
        owning = True if enter[t] else False if leave[t] else owning
        own[t] = owning
    return own


def ending_at(windows, days, length, offset=0):
    """Line a statistic of each window up with the day the window ends on (plus an offset)."""
    out = np.full(length, np.nan)
    out[days - 1 + offset:] = windows[:length - days + 1 - offset]
    return out


def positions(rule, closes):
    family, first, second, level = rule
    n = len(closes)
    with np.errstate(invalid="ignore"):
        if family == "TREND":
            fast = ending_at(sliding_window_view(closes, first).mean(axis=1), first, n)
            slow = ending_at(sliding_window_view(closes, second).mean(axis=1), second, n)
            return fast > slow
        if family == "MOMENTUM":
            before = np.concatenate([np.full(first, np.nan), closes[:-first]])
            return closes > before
        if family == "REVERSION":
            windows = sliding_window_view(closes, first)
            away = (closes - ending_at(windows.mean(axis=1), first, n)) / ending_at(windows.std(axis=1), first, n)
            return held(away <= -level, away >= 0, first - 1)
        high = ending_at(sliding_window_view(closes, first).max(axis=1), first, n, offset=1)
        low = ending_at(sliding_window_view(closes, second).min(axis=1), second, n, offset=1)
        return held(closes > high, closes < low, first)


def daily(closes, own, start, cost):
    moves = np.diff(closes) / closes[:-1]
    now = own[start:-1].astype(float)
    changed = np.abs(np.diff(np.concatenate([[0.0], now])))
    return now * moves[start:] - cost * changed, int(changed.sum()), float(now.mean())


def sharpe(returns, year):
    returns = np.atleast_2d(returns.T).T
    sd = returns.std(axis=0, ddof=1)
    return np.where(sd < 1e-12, 0.0, returns.mean(axis=0) / np.where(sd < 1e-12, 1, sd) * math.sqrt(year))


def middle_rank(values, which):
    level = np.abs(values - values[which]) <= 1e-12
    return int(((values < values[which]) & ~level).sum()) + (int(level.sum()) + 1) / 2


def best_of(values):
    return int(np.flatnonzero(values >= values.max() - 1e-12)[0])


def overfit(matrix, year):
    length = len(matrix) // BLOCKS
    matrix = matrix[len(matrix) - length * BLOCKS:]
    blocks = np.split(matrix, BLOCKS)
    logits, learning, after = [], [], []
    for chosen in itertools.combinations(range(BLOCKS), BLOCKS // 2):
        rest = [b for b in range(BLOCKS) if b not in chosen]
        inside = sharpe(np.concatenate([blocks[b] for b in chosen]), year)
        outside = sharpe(np.concatenate([blocks[b] for b in rest]), year)
        winner = best_of(inside)
        relative = middle_rank(outside, winner) / (matrix.shape[1] + 1)
        logits.append(math.log(relative / (1 - relative)))
        learning.append(inside[winner])
        after.append(outside[winner])
    return {
        "probability": float(np.mean(np.array(logits) <= 1e-12)),
        "lossShare": float(np.mean(np.array(after) < 0)),
        "medianLearning": float(np.median(learning)),
        "medianAfter": float(np.median(after)),
        "splits": len(logits),
    }


def run(closes, families, cost, year):
    closes = np.array(closes, float)
    rules = grid(families)
    start = max(map(warm_up, rules))
    columns, scores = [], []
    for rule in rules:
        returns, trades, exposure = daily(closes, positions(rule, closes), start, cost)
        columns.append(returns)
        scores.append({"rule": list(rule), "sharpe": float(sharpe(returns, year)[0]),
                       "growth": float(np.prod(1 + returns)), "exposure": exposure, "trades": trades})
    matrix = np.column_stack(columns)
    observed = np.array([s["sharpe"] for s in scores])
    holding, _, _ = daily(closes, np.ones(len(closes), bool), start, cost)

    dice, moves, runs = Dice(SHUFFLE_SEED), list(closes[1:] / closes[:-1]), []
    for _ in range(SHUFFLES):
        dice.shuffle(moves)
        path = closes[0] * np.concatenate([[1.0], np.cumprod(moves)])
        shuffled = np.column_stack([daily(path, positions(rule, path), start, cost)[0] for rule in rules])
        runs.append(np.maximum.accumulate(sharpe(shuffled, year)))
    runs = np.array(runs)

    split = math.floor(len(matrix) * 0.7)
    early = best_of(sharpe(matrix[:split], year))
    return {
        "firstDay": start,
        "days": len(matrix),
        "scores": scores,
        "best": best_of(observed),
        "hold": {"sharpe": float(sharpe(holding, year)[0]), "growth": float(np.prod(1 + holding))},
        "luck": {
            "pValue": (1 + int((runs[:, -1] >= observed.max() - 1e-12).sum())) / (1 + SHUFFLES),
            "typicalBest": float(np.median(runs[:, -1])),
            "unusualBest": float(np.quantile(runs[:, -1], 0.95, method="inverted_cdf")),
            "yours": np.maximum.accumulate(observed).tolist(),
            "shuffled": np.median(runs, axis=0).tolist(),
        },
        "overfit": overfit(matrix, year),
        "holdOut": {
            "winner": early,
            "splitAt": split,
            "learning": float(sharpe(matrix[:split, early], year)[0]),
            "after": float(sharpe(matrix[split:, early], year)[0]),
            "holdAfter": float(sharpe(holding[split:], year)[0]),
        },
    }


def drifting_market(rng, days):
    """Prices pulled along by a slow tide that turns now and then, so there really is something for a rule to find."""
    tide, closes = 0.0, [50.0]
    while len(closes) < days:
        tide = 0.96 * tide + rng.normal(0, 0.0012)
        closes.append(closes[-1] * (1 + tide + rng.normal(0, 0.01)))
    return closes


def build():
    rng = np.random.default_rng(1729)
    plain = 80 * np.cumprod(1 + rng.normal(0.0003, 0.015, 700))
    cases = [
        ("Every idea on a market with nothing in it", plain, ["TREND", "MOMENTUM", "REVERSION", "BREAKOUT"], 0.0025, 252),
        ("Momentum and breakout on a market with slow tides in it", drifting_market(rng, 730), ["MOMENTUM", "BREAKOUT"], 0.0, 365),
    ]
    dice = Dice(7)
    uniform = [dice.next() for _ in range(5)]
    ordering = list(range(12))
    Dice(7).shuffle(ordering)
    example = {
        "about": "Generated by tools/strategy_lab_reference.py. Do not edit by hand.",
        "dice": {"seed": 7, "uniform": uniform, "shuffleOfTwelve": ordering, "market": patternless(7, 6, 0.012)},
        "cases": [],
    }
    for name, closes, families, cost, year in cases:
        closes = [round(float(c), 4) for c in closes]
        example["cases"].append({"name": name, "families": families, "cost": cost, "daysPerYear": year,
                                 "closes": closes, "expected": run(closes, families, cost, year)})
    return example


def differences(mine, theirs, where=""):
    if isinstance(mine, dict):
        if set(mine) != set(theirs):
            return [f"{where}: different fields"]
        return [d for key in mine for d in differences(mine[key], theirs[key], f"{where}/{key}")]
    if isinstance(mine, list):
        if len(mine) != len(theirs):
            return [f"{where}: {len(mine)} entries against {len(theirs)}"]
        return [d for i, pair in enumerate(zip(mine, theirs)) for d in differences(*pair, f"{where}/{i}")]
    if isinstance(mine, float) or isinstance(theirs, float):
        return [] if math.isclose(mine, theirs, rel_tol=1e-9, abs_tol=1e-9) else [f"{where}: {mine} against {theirs}"]
    return [] if mine == theirs else [f"{where}: {mine} against {theirs}"]


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--check", action="store_true")
    mode.add_argument("--write", action="store_true")
    args = parser.parse_args()
    example = build()
    if args.write:
        EXAMPLE.write_text(json.dumps(example, indent=1) + "\n")
        print(f"Wrote {EXAMPLE.relative_to(HERE)}")
        return
    found = differences(example, json.loads(EXAMPLE.read_text()))
    if found:
        sys.exit("The committed example does not match the reference:\n  " + "\n  ".join(found[:20]))
    print("The committed example matches the reference.")


if __name__ == "__main__":
    main()
