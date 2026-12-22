import { useEffect, useState } from "react";
import { getPortfolio } from "../lib/api";
import { formatMoney } from "../lib/formatMoney";
import { useMarketStatus } from "../lib/useMarketStatus";
import { useAnimatedNumber } from "../lib/useAnimatedNumber";
import Amount from "./Amount";
import Icon from "./Icon";
import MarketSky from "./MarketSky";
import Skeleton from "./Skeleton";

function Action({ icon, label, onClick, main = false }) {
  return (
    <button
      type="button"
      onClick={onClick}
      className={`h-12 flex items-center justify-center gap-2 px-5 rounded-full text-[15px] font-semibold whitespace-nowrap transition-colors focus-visible:outline-white ${
        main ? "bg-white text-[#0a0d2e] hover:bg-[#dfe4ff]" : "bg-white/15 text-white hover:bg-white/25"
      }`}
    >
      <Icon name={icon} size={18} strokeWidth={2.2} />
      {label}
    </button>
  );
}

// The top of Home: what the account is worth, under the sky over New York at this moment. The sky says
// whether an order placed now fills now. (The value curve lives on the Portfolio tab.)
export default function BalanceHero({ refreshKey, onBuy, onSell, onExchange, onAddMoney }) {
  const [portfolio, setPortfolio] = useState(null);
  const market = useMarketStatus();
  const animatedTotal = useAnimatedNumber(portfolio?.totalValue ?? 0);

  useEffect(() => {
    getPortfolio().then(setPortfolio).catch(() => {});
  }, [refreshKey]);

  if (!portfolio) return <Skeleton className="h-[480px] w-full rounded-[28px]" />;

  // Gain on the money put in (the starting cash plus deposits, less withdrawals), so adding money is not profit.
  const putIn = Number(portfolio.amountPutIn) || 10000;
  const sinceStart = portfolio.totalValue - putIn;
  const sinceStartPct = (sinceStart / putIn) * 100;
  const isUp = sinceStart >= 0;

  return (
    <section aria-label="Balance" className="fade-in">
      <MarketSky status={market}>
        <div className="flex flex-wrap items-end justify-between gap-x-10 gap-y-4">
          <div>
            <p className="text-[15px]">Your practice portfolio</p>
            <Amount value={animatedTotal} className="block font-display text-[clamp(46px,8vw,92px)] leading-[0.98] mt-1" />
            <p className="text-[15px] font-semibold mt-2">
              {isUp ? "+" : "−"}
              {formatMoney(Math.abs(sinceStart))} ({isUp ? "+" : "−"}
              {Math.abs(sinceStartPct).toFixed(2)}%) <span className="font-normal">since you started</span>
            </p>
          </div>
          <dl className="flex gap-8 text-[13px]">
            <div>
              <dt>Invested</dt>
              <dd className="font-mono font-semibold text-lg">{formatMoney(portfolio.holdingsValue)}</dd>
            </div>
            <div>
              <dt>Cash</dt>
              <dd className="font-mono font-semibold text-lg">{formatMoney(portfolio.cashBalance)}</dd>
            </div>
          </dl>
        </div>
        <div className="grid grid-cols-2 sm:flex gap-2.5 mt-6">
          <Action main icon="up" label="Buy" onClick={onBuy} />
          <Action icon="down" label="Sell" onClick={onSell} />
          <Action icon="plus" label="Add money" onClick={onAddMoney} />
          <Action icon="swap" label="Exchange" onClick={onExchange} />
        </div>
      </MarketSky>
    </section>
  );
}
