# When the money is actually yours

A fill is not a transfer. The exchange matches your order today; the depository moves the cash and the shares a
day or two later. Until then, the proceeds of a sale are a promise — and brokers police what you may do with a
promise. Meridian pays out instantly, which is convenient and teaches a habit a real account would punish, so the
settlement panel says what a real cash account would be holding back.

The code is [`SettlementRules.java`](../meridian-backend/src/main/java/com/meridian/backend/settlement/SettlementRules.java)
and [`CashLedger.java`](../meridian-backend/src/main/java/com/meridian/backend/settlement/CashLedger.java), with the
same arithmetic in [`settlement.js`](../meridian-frontend/src/demo/settlement.js) for the browser demo.

## The cycles

| Venue | Cycle | From |
| --- | --- | --- |
| US equities | T+2 | before 28 May 2024 |
| US equities | T+1 | 28 May 2024 |
| UK, EU and Swiss equities | T+2 | before 11 October 2027 |
| UK, EU and Swiss equities | T+1 | 11 October 2027 |
| Crypto | T+0 | always |

The US shortened its cycle first. The SEC adopted *Shortening the Securities Transaction Settlement Cycle* on
15 February 2023 (Release Nos. 34-96930 and IA-6239, File No. S7-05-22, 88 FR 13872) and set the compliance date
at 28 May 2024, from which ["the standard settlement cycle will be T+1"](https://www.investor.gov/introduction-investing/general-resources/news-alerts/alerts-bulletins/investor-bulletins/new-t1-settlement-cycle-what-investors-need-know-investor-bulletin).

The UK, the EU and Switzerland move together on 11 October 2027, which is the interesting date for anyone building
this now. The UK Accelerated Settlement Taskforce published its final implementation plan on 6 February 2025:
["11 October 2027 will be the first trading date in UK cash equities for settlement on a T+1 cycle"](https://acceleratedsettlement.co.uk/publishes-final-implementation-plan/).
UK CSDR is being amended to make it mandatory, and the EU amended CSDR article 5 to the same date. On that Monday,
the Friday before it — still T+2 — and the Monday itself — now T+1 — settle on the same day, which is why the
transition needs a weekend.

The cycle counts **settlement days**, not calendar days: a Thursday fill on T+2 settles on the Monday, and a
holiday inside the cycle pushes it out another day.

## Settled, unsettled, and what you may do with each

The panel splits the cash in two.

- **Settled** — its settlement date has passed. Yours with no strings.
- **On its way** — the proceeds of a sale that has not reached its settlement date.

A broker will usually let you buy against money that is on its way. What it will not let you do is sell what you
bought with it before that money arrives, because then you have closed a trade on cash that never turned up. That
is a **good faith violation**: a position opened with unsettled funds and closed before the funds behind it have
settled. Three of them inside a rolling twelve months and a real account is restricted to settled cash for ninety
days, meaning every opening trade must be paid for with money already in hand. The definitions and the
consequence are as described by [E*TRADE](https://us.etrade.com/knowledge/library/stocks/understanding-cash-account-violations).

Meridian records violations; it does not enforce them. Nothing on this panel holds an order up — the point of a
paper account is to show you the bill, not to send it.

The replay funds each buy from settled cash first and only then from money on its way, earliest arrival first,
which is the order that does an account the most good. Shares are matched first in, first out, so a sale consumes
the oldest lots, and each lot carries the date the money that bought it arrives.

## What is not modelled

- **Free-riding** — buying with money that was never there at all. Meridian rejects an order it cannot fund, so
  the case cannot arise.
- **Cash liquidation violations** and **margin** generally. Both need a credit relationship Meridian does not have.
- **The pattern day trader rule.** It governed margin accounts rather than cash ones, and FINRA has replaced it:
  the SEC approved the replacement with an effective date of 4 June 2026, with brokers allowed to phase it in.
  Modelling the old thresholds would be modelling a rule that no longer exists.
- **A UK or EU settlement calendar.** UK and EU trades settle on weekdays here. A real settlement date spanning a
  UK bank holiday would be a day later than Meridian shows. US trades use the exchange calendar, which is also an
  approximation: a depository's calendar is not quite an exchange's, so a US date straddling Good Friday can be a
  day out.
- **Intraday cut-offs.** Both taskforces expect allocations and confirmations by 23:59 GMT in the UK and 23:00 CET
  in the EU on the trade date itself. Meridian works in whole days and ignores the clock inside them.

## Checking the arithmetic

The figures are not checked against Meridian's own code. `docs/settlement/` holds a worked example — a trade
history crossing both cycle changes and walking an account into a restriction — and
[`tools/settlement_reference.py`](../tools/settlement_reference.py) works out what it comes to a second time, with
numpy's business-day arithmetic over an explicitly listed NYSE holiday calendar and the ledger rules written out
afresh. Three implementations are held to those numbers: the backend, the browser demo, and the reference script
itself, which CI reruns on every push.

```
python3 tools/settlement_reference.py --check    # what CI runs
python3 tools/settlement_reference.py --write    # after a deliberate change
```

Do not edit `docs/settlement/expected.properties` by hand.
