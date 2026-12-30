# The settlement worked example

`trades.csv` is a fictional trade history on fictional symbols, dated to cross both days on which a settlement
cycle changed — the US move to T+1 on 28 May 2024 and the UK, EU and Swiss move on 11 October 2027 — and to walk
an account into three good faith violations and the ninety-day restriction that follows. `holdings.csv` is what
the account held before it starts, and `opening.csv` the cash it opened with. None of it is real market data, and
nothing in it is a claim about any real security.

`expected.properties` is what those trades come to, worked out by `tools/settlement_reference.py` in numpy. Three
implementations are held to it: the backend (`SettlementRules.java` and `CashLedger.java`), the browser demo
(`settlement.js`) and the reference script itself, which CI reruns on every push. The account is read on two
dates: `restricted.*` while the restriction is still running, and `later.*` years afterwards.

Do not edit `expected.properties` by hand; see [docs/settlement.md](../settlement.md).
