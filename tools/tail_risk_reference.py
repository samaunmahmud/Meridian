#!/usr/bin/env python3
"""An independent check on Meridian's tail-risk arithmetic.

`TailRisk.java` works out Value at Risk, Expected Shortfall and three backtests of them. This script works out the
same figures a second time, in numpy and scipy, straight from the published definitions rather than from the Java, and
the numbers it produces are the ones `TailRiskTest` asserts. If the two ever disagree, one of them is wrong and CI
says so instead of the Java quietly grading its own homework.

    python3 tools/tail_risk_reference.py --check    compare with the committed expectations (what CI runs)
    python3 tools/tail_risk_reference.py --write    rewrite them after a deliberate change

Definitions used:
  Expected Shortfall, eq. 9 of C. Acerbi and B. Szekely, "Back-testing expected shortfall", Risk, December 2014:
      the mean of the floor(n * alpha) worst returns.
  Z2, eq. 6 of the same paper:
      Z2 = sum_t [ X_t * I_t / (T * alpha * ES_t) ] + 1, with I_t = 1 when X_t + VaR_t < 0.
  Proportion of failures, P. Kupiec, "Techniques for verifying the accuracy of risk measurement models",
      Journal of Derivatives 3(2), 1995.
  Independence, P. Christoffersen, "Evaluating interval forecasts", International Economic Review 39(4), 1998.
The 2.5% tail is the level the Basel market-risk framework measures Expected Shortfall over (BCBS, MAR33).
"""
import argparse
import math
import pathlib
import sys

import numpy as np
from scipy import stats

HERE = pathlib.Path(__file__).resolve().parent.parent
FIXTURES = HERE / "docs/tail"
RETURNS = FIXTURES / "returns.csv"
EXPECTED = FIXTURES / "expected.properties"
TAIL = 0.025
WINDOW = 250


def historical_var(returns, tail):
    """The loss the tail starts at, as a positive fraction. Linear interpolation between neighbouring days."""
    return -float(np.quantile(np.asarray(returns, float), tail, method="linear"))


def historical_es(returns, tail):
    """Acerbi and Szekely eq. 9: the mean of the floor(n * tail) worst days, as a positive loss."""
    ordered = np.sort(np.asarray(returns, float))
    worst = int(np.floor(len(ordered) * tail))
    return None if worst < 1 else -float(ordered[:worst].mean())


def gaussian_var(returns, tail):
    mean, sd = float(np.mean(returns)), float(np.std(returns, ddof=1))
    return -(mean + sd * stats.norm.ppf(tail))


def gaussian_es(returns, tail):
    mean, sd = float(np.mean(returns)), float(np.std(returns, ddof=1))
    return -(mean - sd * stats.norm.pdf(stats.norm.ppf(tail)) / tail)


def kupiec(days, breaches, tail):
    if breaches == 0:
        return -2.0 * days * math.log(1 - tail)
    if breaches == days:
        return -2.0 * days * math.log(tail)
    observed = breaches / days
    return -2.0 * ((days - breaches) * math.log(1 - tail) + breaches * math.log(tail)
                   - (days - breaches) * math.log(1 - observed) - breaches * math.log(observed))


def independence(flags):
    counts = {(a, b): 0 for a in (0, 1) for b in (0, 1)}
    for before, after in zip(flags[:-1], flags[1:]):
        counts[(before, after)] += 1
    n00, n01, n10, n11 = counts[(0, 0)], counts[(0, 1)], counts[(1, 0)], counts[(1, 1)]
    pairs = n00 + n01 + n10 + n11
    if pairs == 0 or n01 + n11 == 0:
        return 0.0

    def log_likelihood(p, zeros, ones):
        return 0.0 if p <= 0 or p >= 1 else zeros * math.log(1 - p) + ones * math.log(p)

    pooled = (n01 + n11) / pairs
    after_calm = n01 / (n00 + n01) if n00 + n01 else 0.0
    after_breach = n11 / (n10 + n11) if n10 + n11 else 0.0
    under_null = log_likelihood(pooled, n00 + n10, n01 + n11)
    under_markov = log_likelihood(after_calm, n00, n01) + log_likelihood(after_breach, n10, n11)
    return -2.0 * (under_null - under_markov)


def backtest(daily, tail, window):
    """Walk forward: every forecast is made from the window before the day it is judged on."""
    daily = np.asarray(daily, float)
    actuals, var_forecasts, es_forecasts = [], [], []
    for t in range(window, len(daily)):
        past = daily[t - window:t]
        var_forecasts.append(historical_var(past, tail))
        es_forecasts.append(historical_es(past, tail))
        actuals.append(daily[t])
    actuals = np.array(actuals)
    var_forecasts = np.array(var_forecasts)
    es_forecasts = np.array(es_forecasts)
    flags = [int(f) for f in (actuals + var_forecasts < 0)]
    breaches = sum(flags)
    z2 = None
    if breaches:
        indicator = np.array(flags, float)
        z2 = float(np.sum(actuals * indicator / (len(actuals) * tail * es_forecasts)) + 1.0)
    return {
        "backtest.days": len(actuals),
        "backtest.breaches": breaches,
        "backtest.expected": len(actuals) * tail,
        "backtest.kupiec": kupiec(len(actuals), breaches, tail),
        "backtest.independence": independence(flags),
        "backtest.z2": z2,
    }


def compute():
    daily = np.loadtxt(RETURNS)
    figures = {
        "returns": len(daily),
        "tail": TAIL,
        "window": WINDOW,
        "historical.var": historical_var(daily, TAIL),
        "historical.es": historical_es(daily, TAIL),
        "normal.var": gaussian_var(daily, TAIL),
        "normal.es": gaussian_es(daily, TAIL),
        "historical.es.tenDay": historical_es(daily, TAIL) * math.sqrt(10),
        "chi2.1dof.5pct": float(stats.chi2.ppf(0.95, 1)),
        "chi2.2dof.5pct": float(stats.chi2.ppf(0.95, 2)),
        "normal.inverse.025": float(stats.norm.ppf(TAIL)),
    }
    figures.update(backtest(daily, TAIL, WINDOW))
    return figures


def render(figures):
    lines = ["# Worked out by tools/tail_risk_reference.py from docs/tail/returns.csv, in numpy and scipy.",
             "# TailRiskTest asserts these; CI reruns the script to check they are still what the maths says.",
             "# Do not edit by hand: run `python3 tools/tail_risk_reference.py --write`."]
    for key, value in figures.items():
        lines.append(f"{key}={value!r}" if isinstance(value, int) and not isinstance(value, bool)
                     else f"{key}={value:.17g}")
    return "\n".join(lines) + "\n"


def parse(text):
    out = {}
    for line in text.splitlines():
        if line.strip() and not line.startswith("#"):
            key, _, value = line.partition("=")
            out[key.strip()] = float(value)
    return out


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="compare with the committed expectations")
    parser.add_argument("--write", action="store_true", help="rewrite the committed expectations")
    args = parser.parse_args()
    figures = compute()
    if args.write:
        EXPECTED.write_text(render(figures))
        print(f"wrote {EXPECTED}")
        return 0
    committed = parse(EXPECTED.read_text())
    bad = []
    for key, value in figures.items():
        if key not in committed:
            bad.append(f"{key}: missing from {EXPECTED.name}")
        elif value is None:
            continue
        elif not math.isclose(float(value), committed[key], rel_tol=1e-12, abs_tol=1e-15):
            bad.append(f"{key}: reference {value!r}, committed {committed[key]!r}")
    for key in committed:
        if key not in figures:
            bad.append(f"{key}: in {EXPECTED.name} but the reference no longer produces it")
    if bad:
        print("The committed tail-risk expectations no longer match the reference:", *bad, sep="\n  ")
        return 1
    print(f"{len(figures)} tail-risk figures match the reference implementation.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
