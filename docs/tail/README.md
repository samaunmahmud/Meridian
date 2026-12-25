# The tail-risk worked example

`returns.csv` is 600 daily returns as fractions, oldest first: draws from a Student t with 4 degrees of freedom, scaled
to roughly a 1.2% daily spread with a slight upward drift, so the tail is fatter than a bell curve the way real returns
are. It is a fixture, not real market data, and nothing about it is a claim about any real security.

`expected.properties` is what those 600 days come to, worked out by `tools/tail_risk_reference.py` in numpy and scipy.
Three implementations are held to it: the backend (`TailRisk.java`), the browser demo (`tailRisk.js`) and the reference
script itself, which CI reruns on every push. Do not edit either file by hand; see
[docs/tail-risk.md](../tail-risk.md).
