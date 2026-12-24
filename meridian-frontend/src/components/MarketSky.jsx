import { useEffect, useState } from "react";
import { duration, newYorkTime, SKIES, skyAt, sunAt, sunPath, todaysSession } from "../lib/marketDay";
import { formatWhen } from "../lib/marketStatus";

// Fixed places, so the stars don't jump on every update.
const STARS = [[40, 30], [96, 74], [170, 22], [232, 58], [318, 18], [402, 44], [476, 78], [560, 26], [640, 62], [716, 20], [794, 50], [868, 84], [930, 30], [975, 66]];

const clock = (date) => date.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });

/** The answer to "if I order now, when does it fill?" */
function sentence(stocks, now) {
  if (stocks.open) {
    return {
      title: stocks.nextClose ? `New York is open for another ${duration(new Date(stocks.nextClose) - now)}` : "New York is open",
      text: "Market orders for stocks fill straight away.",
    };
  }
  return {
    title: `New York opens in ${duration(new Date(stocks.nextOpen) - now)}`,
    text: `Order a stock now and it fills at the open, ${formatWhen(stocks.nextOpen, now)}. Crypto trades now.`,
  };
}

/**
 * The sky over New York at this moment, with the sun on its way across. The thick part of its path is the
 * trading session. Without a market status it is only a sky.
 */
export default function MarketSky({ status, children }) {
  const [now, setNow] = useState(() => new Date());
  useEffect(() => {
    const timer = setInterval(() => setNow(new Date()), 30000);
    return () => clearInterval(timer);
  }, []);

  const { minutes } = newYorkTime(now);
  const sky = skyAt(minutes);
  const stocks = status?.stocks;
  const session = stocks && todaysSession(stocks, now);
  const words = stocks && (stocks.open || stocks.nextOpen) ? sentence(stocks, now) : null;
  const sun = sunAt(minutes);
  const isUp = sun.y < 100;
  const place = (m) => ({ left: `${sunAt(m).x / 10}%` });

  return (
    <div className="market-sky" data-sky={sky} style={{ backgroundImage: `linear-gradient(${SKIES[sky].join(", ")})` }}>
      <div className="relative z-10 px-5 sm:px-9 pt-7 sm:pt-9">{children}</div>

      <div className="market-sky-arc" aria-hidden="true">
        <svg viewBox="0 0 1000 200" preserveAspectRatio="none">
          <line x1="0" x2="1000" y1="100" y2="100" className="sky-horizon" />
          <path d={sunPath(0, 1440)} className="sky-path" />
          {session && <path d={sunPath(session.open, session.close)} className="sky-session" />}
          <line x1="500" x2="500" y1="0" y2="200" className="sky-meridian" />
        </svg>
        {sky === "night" && STARS.map(([x, y]) => <i key={x} className="sky-star" style={{ left: `${x / 10}%`, top: `${y / 2}%` }} />)}
        <span className={`sky-sun${isUp ? "" : " sky-sun-down"}`} style={{ left: `${sun.x / 10}%`, top: `${sun.y / 2}%` }} />
        {session && (
          <>
            {/* Each label sits outside the thick part it names, so a short session does not run them together. */}
            <span className="sky-label sky-label-open" style={place(session.open)}><span className="hidden sm:inline">Opens </span>{clock(session.opensAt)}</span>
            <span className="sky-label sky-label-close" style={place(session.close)}><span className="hidden sm:inline">Closes </span>{clock(session.closesAt)}</span>
          </>
        )}
      </div>

      {words && (
        <div className="market-sky-words">
          <p className="font-display text-[19px] sm:text-[22px] leading-tight">{words.title}</p>
          <p className="text-sm mt-1">{words.text}</p>
        </div>
      )}
    </div>
  );
}
