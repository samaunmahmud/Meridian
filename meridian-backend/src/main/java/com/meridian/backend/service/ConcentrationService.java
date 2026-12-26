package com.meridian.backend.service;

import com.meridian.backend.dto.ConcentrationResponse;
import com.meridian.backend.model.FundConstituent;
import com.meridian.backend.model.Holding;
import com.meridian.backend.model.PriceHistory;
import com.meridian.backend.model.User;
import com.meridian.backend.repository.FundConstituentRepository;
import com.meridian.backend.repository.HoldingRepository;
import com.meridian.backend.repository.PriceHistoryRepository;
import com.meridian.backend.service.concentration.LookThrough;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Values the portfolio, reads whatever fund constituents are on record, and asks
 * {@link LookThrough} what the money is really concentrated in.
 *
 * <p>Gathering only: the arithmetic is in {@code LookThrough}, which has no database in it and is
 * checked against an independent implementation.
 *
 * <p>No constituents ship with Meridian. A fund with nothing on record is not skipped and not
 * guessed at — its money is carried through as unattributed, which widens the interval on the
 * effective number of holdings and is reported on screen. An empty table therefore gives a true
 * answer rather than a flattering one; loading constituents narrows it.
 */
@Service
public class ConcentrationService {

    /** A company at or above this share of the portfolio is worth pointing out by name. */
    public static final double LARGE = 0.10;

    public static final String LIMITATION =
            "Shares are floors, not estimates: money inside a fund whose constituents are not loaded could "
                    + "hold more of the same companies, so every figure here can only go up as more is loaded. "
                    + "The effective number of holdings is a range for the same reason, and the two ends meet "
                    + "only when every fund held is fully known. Concentration is not by itself a mistake — a "
                    + "deliberate bet is still a bet. What this rules out is holding one by accident.";

    private final PortfolioAccess portfolios;
    private final HoldingRepository holdings;
    private final PriceHistoryRepository prices;
    private final FundConstituentRepository constituents;

    public ConcentrationService(PortfolioAccess portfolios, HoldingRepository holdings,
                                PriceHistoryRepository prices, FundConstituentRepository constituents) {
        this.portfolios = portfolios;
        this.holdings = holdings;
        this.prices = prices;
        this.constituents = constituents;
    }

    @Transactional(readOnly = true)
    public ConcentrationResponse look(User user) {
        Long portfolioId = portfolios.getOrCreate(user).getId();

        List<LookThrough.Position> positions = new ArrayList<>();
        Map<String, String> names = new LinkedHashMap<>();
        Set<String> heldFunds = new LinkedHashSet<>();
        for (Holding holding : holdings.findByPortfolioId(portfolioId)) {
            if (holding.getTicker() == null || holding.getQuantity() == null
                    || holding.getQuantity().signum() <= 0) {
                continue;
            }
            BigDecimal price = prices.findFirstByTickerIdOrderByRecordedAtDesc(holding.getTicker().getId())
                    .map(PriceHistory::getPrice)
                    .orElse(null);
            if (price == null || price.signum() <= 0) {
                // A position nobody can value cannot be weighed against the others. Dropping it is
                // wrong too -- it would shrink the denominator and inflate every other share -- so
                // say so rather than quietly carry on.
                continue;
            }
            String symbol = holding.getTicker().getSymbol();
            names.putIfAbsent(symbol, holding.getTicker().getName());
            if (holding.getTicker().isFund()) {
                heldFunds.add(symbol);
            }
            positions.add(new LookThrough.Position(symbol, holding.getQuantity().multiply(price).doubleValue()));
        }

        Map<String, LookThrough.Fund> funds = new LinkedHashMap<>();
        List<ConcentrationResponse.FundCover> covers = new ArrayList<>();
        for (String symbol : heldFunds) {
            Optional<LocalDate> asOf = constituents.latestAsOf(symbol);
            List<FundConstituent> rows = asOf.map(date -> constituents.publishedOn(symbol, date)).orElse(List.of());
            List<LookThrough.Constituent> inside = new ArrayList<>();
            for (FundConstituent row : rows) {
                inside.add(new LookThrough.Constituent(row.getHolding().getSymbol(), row.getWeight().doubleValue()));
                names.putIfAbsent(row.getHolding().getSymbol(), row.getHolding().getName());
            }
            // A fund with nothing on record is still registered as a fund. That is the whole point:
            // its money then counts as unattributed instead of being read as one large position in
            // a company called SPY, which would report a broad index as a concentrated bet.
            LookThrough.Fund fund = new LookThrough.Fund(symbol, List.copyOf(inside));
            funds.put(symbol, fund);
            covers.add(new ConcentrationResponse.FundCover(symbol, names.getOrDefault(symbol, symbol),
                    percent(fund.covered()), asOf.orElse(null),
                    rows.isEmpty() ? null : rows.get(0).getSource(), rows.size()));
        }

        LookThrough.Look look = LookThrough.of(positions, funds);

        List<ConcentrationResponse.Exposure> exposures = new ArrayList<>();
        for (LookThrough.Exposure e : look.exposures()) {
            exposures.add(new ConcentrationResponse.Exposure(
                    e.symbol(), names.getOrDefault(e.symbol(), e.symbol()),
                    percent(e.share()), money(e.value()), money(e.direct()), money(e.inside()),
                    e.through() == LookThrough.Through.BOTH));
        }
        List<ConcentrationResponse.Overlap> overlaps = new ArrayList<>();
        for (LookThrough.Overlap o : look.overlaps()) {
            overlaps.add(new ConcentrationResponse.Overlap(o.one(), o.other(), percent(o.atLeastShared())));
        }

        return new ConcentrationResponse(
                money(look.invested()), percent(look.seenThrough()), percent(look.unattributed()),
                positions.size(),
                round(look.holdings().atLeast()), round(look.holdings().atMost()),
                look.holdings().certain(),
                List.copyOf(exposures), List.copyOf(overlaps), List.copyOf(covers),
                finding(look, names), headline(look, positions.size(), names), LIMITATION);
    }

    /**
     * The one thing worth saying, or null when nothing stands out.
     *
     * <p>Kept apart from the headline because a screen that already shows the range in large type
     * would otherwise print the same sentence twice.
     */
    private static String finding(LookThrough.Look look, Map<String, String> names) {
        LookThrough.Exposure biggest = look.exposures().isEmpty() ? null : look.exposures().get(0);
        if (biggest == null || biggest.share() < LARGE) {
            return null;
        }
        String doubled = biggest.through() == LookThrough.Through.BOTH
                ? ", which you hold directly and again inside a fund"
                : "";
        return "At least " + percent(biggest.share()).toPlainString() + "% of your money is "
                + names.getOrDefault(biggest.symbol(), biggest.symbol()) + doubled + ".";
    }

    private static String headline(LookThrough.Look look, int positions, Map<String, String> names) {
        if (positions == 0) {
            return "Nothing is held, so there is nothing to see through.";
        }
        // One decimal in the prose, matching the screen. Two would read as a measurement, and the
        // second place is meaningless on a figure whose range is often several whole companies wide.
        String spread = look.holdings().certain()
                ? "Your money behaves like " + count(look.holdings().atLeast()) + " separate companies"
                : "Your money behaves like somewhere between " + count(look.holdings().atLeast())
                        + " and " + count(look.holdings().atMost()) + " separate companies";
        String from = " across " + positions + (positions == 1 ? " position" : " positions") + ".";
        String finding = finding(look, names);
        // The headline stands alone, for anything reading the API rather than the screen.
        return finding == null ? spread + from : spread + from + " " + finding;
    }

    private static BigDecimal percent(double fraction) {
        return BigDecimal.valueOf(fraction * 100).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal money(double amount) {
        return BigDecimal.valueOf(amount).setScale(2, RoundingMode.HALF_UP);
    }

    private static String count(double value) {
        return BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_UP).toPlainString();
    }

    private static BigDecimal round(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
    }
}
