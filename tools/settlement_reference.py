#!/usr/bin/env python3
"""An independent check on Meridian's settlement arithmetic.

`SettlementRules.java` works out the day a trade settles, and `CashLedger.java` replays a trade history into
settled cash, money still on its way, and the good faith violations a cash brokerage account would have recorded.
This script works those figures out a second time -- the dates with numpy's business-day arithmetic and an
explicitly listed exchange holiday calendar, the ledger straight from the published rules rather than from the
Java -- and the numbers it produces are the ones `SettlementFixtureTest` and the browser demo assert. If the
implementations ever disagree, one of them is wrong and CI says so instead of the Java grading its own homework.

    python3 tools/settlement_reference.py --check    compare with the committed expectations (what CI runs)
    python3 tools/settlement_reference.py --write    rewrite them after a deliberate change

Rules used:
  US equities settle T+1 from 28 May 2024 and T+2 before it. SEC, "Shortening the Securities Transaction
      Settlement Cycle", Release Nos. 34-96930 and IA-6239, adopted 15 February 2023, 88 FR 13872; the
      compliance date is 28 May 2024, from which "the standard settlement cycle will be T+1"
      (https://www.sec.gov/exams/educationhelpguidesfaqs/t1-faq).
  UK and EU equities settle T+1 from 11 October 2027 and T+2 before it. UK Accelerated Settlement Taskforce
      final implementation plan, published 6 February 2025: "11 October 2027 will be the first trading date in
      UK cash equities for settlement on a T+1 cycle" (https://acceleratedsettlement.co.uk/
      publishes-final-implementation-plan/). The EU amendment to CSDR article 5 applies from the same date.
  Crypto settles T+0: an on-chain transfer settles on confirmation.
  A good faith violation is a position "opened with unsettled funds" and closed "before the funds used to make
      the opening trade have settled". Three inside a rolling twelve months restrict the account to settled
      cash for ninety days (E*TRADE, "Understanding cash account violations", 28 May 2024).

The 2024 holidays below are the NYSE full-market closures published by NYSE Group on 10 November 2023; they are
listed rather than computed so that this side of the check shares no calendar code with the Java.
"""
import argparse
import csv
import pathlib
import sys
from collections import deque
from datetime import date
from decimal import Decimal

import numpy as np

HERE = pathlib.Path(__file__).resolve().parent.parent
FIXTURES = HERE / "docs/settlement"
EXPECTED = FIXTURES / "expected.properties"

US_T1_FROM = date(2024, 5, 28)
UK_EU_T1_FROM = date(2027, 10, 11)
VIOLATION_WINDOW_MONTHS = 12
VIOLATIONS_BEFORE_RESTRICTION = 3
RESTRICTION_DAYS = 90

# NYSE full-market holidays, as published. Only the years the fixture trades in are needed.
NYSE_HOLIDAYS = [
    "2024-01-01", "2024-01-15", "2024-02-19", "2024-03-29", "2024-05-27",
    "2024-06-19", "2024-07-04", "2024-09-02", "2024-11-28", "2024-12-25",
]
US_CALENDAR = np.busdaycalendar(holidays=NYSE_HOLIDAYS)
# UK and EU settlement days are modelled as weekdays only: Meridian does not carry a UK bank holiday
# calendar, which docs/settlement.md states as a known limitation.
UK_EU_CALENDAR = np.busdaycalendar()


def cycle_days(venue: str, trade_date: date) -> int:
    if venue == "CRYPTO":
        return 0
    if venue == "US":
        return 2 if trade_date < US_T1_FROM else 1
    if venue == "UK_EU":
        return 2 if trade_date < UK_EU_T1_FROM else 1
    raise ValueError(f"unknown venue: {venue}")


def settlement_date(venue: str, trade_date: date) -> date:
    days = cycle_days(venue, trade_date)
    if days == 0:
        return trade_date
    calendar = US_CALENDAR if venue == "US" else UK_EU_CALENDAR
    # roll="backward" matches the convention SettlementRules states: the cycle counts settlement days
    # strictly after the trade date, so a date that is itself closed settles on the next open day for T+1
    # rather than the one after it. Nothing fills on a closed day, but a history can carry one.
    return np.busday_offset(trade_date.isoformat(), days, roll="backward", busdaycal=calendar).astype(date)


def months_before(day: date, months: int) -> date:
    """The same calendar day `months` months earlier, clamped to the end of a shorter month."""
    month_index = (day.year * 12 + day.month - 1) - months
    year, month = divmod(month_index, 12)
    month += 1
    last = [31, 29 if year % 4 == 0 and (year % 100 != 0 or year % 400 == 0) else 28,
            31, 30, 31, 30, 31, 31, 30, 31, 30, 31][month - 1]
    return date(year, month, min(day.day, last))


def read_csv(name):
    rows = []
    with (FIXTURES / name).open() as handle:
        for row in csv.DictReader(line for line in handle if not line.startswith("#")):
            rows.append(row)
    return rows


def replay(as_of: date):
    opening = {r["currency"]: Decimal(r["amount"]) for r in read_csv("opening.csv")}
    # Pre-held shares: paid for long ago, so no unsettled money stands behind them.
    lots = {}
    for row in read_csv("holdings.csv"):
        lots.setdefault(row["symbol"], deque()).append(
            {"buy_order_id": 0, "quantity": Decimal(row["quantity"]), "funds_settle_on": None,
             "unsettled_used": Decimal(0)})

    fills = []
    for row in read_csv("trades.csv"):
        trade_date = date.fromisoformat(row["trade_date"])
        fills.append({
            "order_id": int(row["order_id"]),
            "symbol": row["symbol"],
            "buy": row["side"] == "BUY",
            "quantity": Decimal(row["quantity"]),
            "amount": Decimal(row["amount"]),
            "currency": row["currency"],
            "trade_date": trade_date,
            "settlement_date": settlement_date(row["venue"], trade_date),
        })
    fills.sort(key=lambda f: (f["trade_date"], f["order_id"]))

    settled = dict(opening)
    receivables = {}
    violations = []

    def credit_matured(currency, up_to):
        queue = receivables.get(currency)
        if not queue:
            return
        for r in list(queue):
            if r["settlement_date"] <= up_to and r["amount"] > 0:
                settled[currency] = settled.get(currency, Decimal(0)) + r["amount"]
                r["amount"] = Decimal(0)
        while queue and queue[0]["amount"] == 0:
            queue.popleft()

    for fill in fills:
        currency = fill["currency"]
        credit_matured(currency, fill["trade_date"])

        if fill["buy"]:
            cost = fill["amount"]
            from_settled = max(Decimal(0), min(settled.get(currency, Decimal(0)), cost))
            settled[currency] = settled.get(currency, Decimal(0)) - from_settled
            shortfall = cost - from_settled
            unsettled_used = Decimal(0)
            funds_settle_on = None

            queue = receivables.get(currency)
            while shortfall > 0 and queue:
                head = queue[0]
                taken = min(head["amount"], shortfall)
                head["amount"] -= taken
                shortfall -= taken
                unsettled_used += taken
                if funds_settle_on is None or head["settlement_date"] > funds_settle_on:
                    funds_settle_on = head["settlement_date"]
                if head["amount"] == 0:
                    queue.popleft()
            if shortfall > 0:
                settled[currency] = settled.get(currency, Decimal(0)) - shortfall

            lots.setdefault(fill["symbol"], deque()).append(
                {"buy_order_id": fill["order_id"], "quantity": fill["quantity"],
                 "funds_settle_on": funds_settle_on, "unsettled_used": unsettled_used})
        else:
            remaining = fill["quantity"]
            held = lots.get(fill["symbol"])
            flagged = False
            while remaining > 0 and held:
                lot = held[0]
                taken = min(lot["quantity"], remaining)
                lot["quantity"] -= taken
                remaining -= taken
                if (not flagged and lot["funds_settle_on"] is not None
                        and fill["trade_date"] < lot["funds_settle_on"]):
                    violations.append({
                        "sell_order_id": fill["order_id"], "buy_order_id": lot["buy_order_id"],
                        "symbol": fill["symbol"], "currency": currency, "trade_date": fill["trade_date"],
                        "funds_settle_on": lot["funds_settle_on"], "unsettled_used": lot["unsettled_used"],
                    })
                    flagged = True
                if lot["quantity"] == 0:
                    held.popleft()

            if fill["settlement_date"] > fill["trade_date"]:
                receivables.setdefault(currency, deque()).append(
                    {"order_id": fill["order_id"], "symbol": fill["symbol"], "amount": fill["amount"],
                     "trade_date": fill["trade_date"], "settlement_date": fill["settlement_date"]})
            else:
                settled[currency] = settled.get(currency, Decimal(0)) + fill["amount"]

    for currency in list(receivables):
        credit_matured(currency, as_of)

    unsettled = {}
    pending = []
    for currency, queue in receivables.items():
        for r in queue:
            if r["amount"] == 0:
                continue
            unsettled[currency] = unsettled.get(currency, Decimal(0)) + r["amount"]
            pending.append({**r, "currency": currency})
    pending.sort(key=lambda p: (p["settlement_date"], p["order_id"]))

    restricted_until = None
    for i in range(len(violations) - 1, VIOLATIONS_BEFORE_RESTRICTION - 2, -1):
        third = violations[i]
        first = violations[i - (VIOLATIONS_BEFORE_RESTRICTION - 1)]
        within = first["trade_date"] >= months_before(third["trade_date"], VIOLATION_WINDOW_MONTHS)
        lifts = date.fromordinal(third["trade_date"].toordinal() + RESTRICTION_DAYS)
        if within and as_of < lifts:
            restricted_until = lifts
            break

    return fills, settled, unsettled, pending, violations, restricted_until


# The account is read twice: once while the restriction is still running, and once years later when
# everything but the last UK sale has settled.
AS_OF = {"restricted": date(2024, 10, 10), "later": date(2027, 10, 13)}


def expectations():
    out = {}
    fills, *_ = replay(AS_OF["later"])
    for fill in fills:
        out[f"settles.{fill['order_id']}"] = fill["settlement_date"].isoformat()

    for label, as_of in AS_OF.items():
        _, settled, unsettled, pending, violations, restricted_until = replay(as_of)
        out[f"{label}.asOf"] = as_of.isoformat()
        for currency in sorted(set(settled) | set(unsettled)):
            out[f"{label}.settled.{currency}"] = f"{settled.get(currency, Decimal(0)):.4f}"
            out[f"{label}.unsettled.{currency}"] = f"{unsettled.get(currency, Decimal(0)):.4f}"
        out[f"{label}.pending.count"] = str(len(pending))
        for n, p in enumerate(pending):
            out[f"{label}.pending.{n}.orderId"] = str(p["order_id"])
            out[f"{label}.pending.{n}.amount"] = f"{p['amount']:.4f}"
            out[f"{label}.pending.{n}.settles"] = p["settlement_date"].isoformat()
        out[f"{label}.violations.count"] = str(len(violations))
        for n, v in enumerate(violations):
            out[f"{label}.violations.{n}.sellOrderId"] = str(v["sell_order_id"])
            out[f"{label}.violations.{n}.buyOrderId"] = str(v["buy_order_id"])
            out[f"{label}.violations.{n}.symbol"] = v["symbol"]
            out[f"{label}.violations.{n}.tradeDate"] = v["trade_date"].isoformat()
            out[f"{label}.violations.{n}.fundsSettleOn"] = v["funds_settle_on"].isoformat()
            out[f"{label}.violations.{n}.unsettledUsed"] = f"{v['unsettled_used']:.4f}"
        out[f"{label}.restrictedUntil"] = restricted_until.isoformat() if restricted_until else "none"
    return out


def read_expected():
    values = {}
    for line in EXPECTED.read_text().splitlines():
        if not line.strip() or line.startswith("#"):
            continue
        key, _, value = line.partition("=")
        values[key.strip()] = value.strip()
    return values


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="compare with the committed expectations")
    parser.add_argument("--write", action="store_true", help="rewrite the committed expectations")
    args = parser.parse_args()
    if args.check == args.write:
        parser.error("pass exactly one of --check and --write")

    produced = expectations()

    if args.write:
        lines = ["# Worked out by tools/settlement_reference.py. Do not edit by hand; see docs/settlement.md.",
                 "# Settlement dates, the settled and unsettled split, outstanding receivables and every good",
                 "# faith violation in docs/settlement/trades.csv, read on each asOf date below.", ""]
        lines += [f"{key}={value}" for key, value in produced.items()]
        EXPECTED.write_text("\n".join(lines) + "\n")
        print(f"wrote {EXPECTED.relative_to(HERE)} ({len(produced)} values)")
        return 0

    expected = read_expected()
    problems = []
    for key in sorted(set(produced) | set(expected)):
        mine, theirs = produced.get(key), expected.get(key)
        if mine != theirs:
            problems.append(f"  {key}: committed {theirs!r}, reference says {mine!r}")
    if problems:
        print(f"{EXPECTED.relative_to(HERE)} disagrees with the reference:", file=sys.stderr)
        print("\n".join(problems), file=sys.stderr)
        return 1
    print(f"{len(produced)} values agree with {EXPECTED.relative_to(HERE)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
