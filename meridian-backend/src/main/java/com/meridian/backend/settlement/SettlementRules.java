package com.meridian.backend.settlement;

import java.time.LocalDate;
import java.time.Month;
import java.util.function.Predicate;

/**
 * How long a trade takes to settle, and therefore the day the cash or the stock actually changes hands.
 *
 * <p>A fill is not a transfer. The exchange matches the order today; the central securities depository moves
 * the money and the shares a day or two later, and until then the proceeds of a sale are a promise rather than
 * cash. Brokers police what you may do with that promise, so a paper broker that pays out instantly teaches a
 * habit a real account would punish. These are the cycles, by venue and by trade date:
 *
 * <ul>
 *   <li><b>US equities</b> — T+1 from 28 May 2024, T+2 before it. The SEC adopted "Shortening the
 *       Securities Transaction Settlement Cycle" on 15 February 2023 (Release Nos. 34-96930, IA-6239,
 *       File No. S7-05-22; 88 FR 13872) and set the compliance date at 28 May 2024, from which "the
 *       standard settlement cycle will be T+1".</li>
 *   <li><b>UK and EU equities</b> — T+2 until 8 October 2027, T+1 from 11 October 2027, the first trading
 *       date on the shorter cycle. The UK Accelerated Settlement Taskforce set it in the final implementation
 *       plan it published on 6 February 2025, with the support of HM Treasury, the FCA and the Bank of
 *       England; the EU amended CSDR article 5 to the same date (Official Journal, 14 October 2025) and
 *       Switzerland follows on the same day.</li>
 *   <li><b>Crypto</b> — T+0. An on-chain transfer settles when it confirms; there is no depository to wait for.</li>
 * </ul>
 *
 * <p>The cycle counts <em>settlement</em> days strictly after the trade date, not calendar days: a Thursday
 * fill on T+2 settles on Monday, and a trade dated on a closed day settles on the next open day for T+1 rather
 * than the one after it.
 * Which days those are is the caller's business — {@link #settlementDate} takes the test as a predicate — so
 * that this class stays arithmetic and nothing else, and can be checked without a database or a clock.
 *
 * <p>One simplification, stated plainly: Meridian settles US trades on exchange trading days. A depository's
 * calendar is not quite an exchange's — Good Friday closes the stock market while some payment systems stay
 * open — so a settlement date that straddles one of those days can be a day out from a real broker's.
 */
public final class SettlementRules {

    /** The day the US cycle shortened to T+1: the first trade date to settle the next day. */
    public static final LocalDate US_T1_FROM = LocalDate.of(2024, Month.MAY, 28);

    /** The first UK, EU and Swiss trade date to settle on T+1. */
    public static final LocalDate UK_EU_T1_FROM = LocalDate.of(2027, Month.OCTOBER, 11);

    private SettlementRules() {
    }

    /** How many settlement days after the trade date the trade settles, for a venue and a trade date. */
    public static int cycleDays(SettlementVenue venue, LocalDate tradeDate) {
        return switch (venue) {
            case CRYPTO -> 0;
            case US -> tradeDate.isBefore(US_T1_FROM) ? 2 : 1;
            case UK_EU -> tradeDate.isBefore(UK_EU_T1_FROM) ? 2 : 1;
        };
    }

    /**
     * The date a trade settles: {@code cycleDays} settlement days after the trade date, skipping any day the
     * predicate rejects. A T+0 trade settles on its trade date, whatever day that is.
     *
     * @param isSettlementDay true for a day the depository moves money on
     */
    public static LocalDate settlementDate(LocalDate tradeDate, int cycleDays, Predicate<LocalDate> isSettlementDay) {
        if (cycleDays < 0) throw new IllegalArgumentException("cycleDays must not be negative: " + cycleDays);
        if (cycleDays == 0) return tradeDate;
        LocalDate day = tradeDate;
        for (int moved = 0; moved < cycleDays; ) {
            day = day.plusDays(1);
            if (isSettlementDay.test(day)) moved++;
        }
        return day;
    }

    /** The date a trade settles, for a venue: {@link #cycleDays} then {@link #settlementDate}. */
    public static LocalDate settlementDate(SettlementVenue venue, LocalDate tradeDate,
                                           Predicate<LocalDate> isSettlementDay) {
        return settlementDate(tradeDate, cycleDays(venue, tradeDate), isSettlementDay);
    }
}
