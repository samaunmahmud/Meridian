package com.meridian.backend;

import com.meridian.backend.settlement.CashLedger;
import com.meridian.backend.settlement.SettlementRules;
import com.meridian.backend.settlement.SettlementVenue;
import com.meridian.backend.market.MarketCalendar;

import java.io.IOException;
import java.io.Reader;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.Predicate;

/**
 * The worked example Meridian's settlement arithmetic is held to: a trade history that crosses both days on
 * which a settlement cycle changed, and the figures `tools/settlement_reference.py` works out from it with
 * numpy's business-day arithmetic and an explicitly listed exchange holiday calendar.
 *
 * <p>It lives in `docs/settlement/` rather than in this module's resources because the browser demo's copy of
 * the same arithmetic is checked against the same numbers (see `settlement.test.js`): one worked example, three
 * implementations. Tests run from the module directory, so the folder is one level up.
 */
public final class SettlementFixture {

    public static final Path FOLDER = Path.of("..", "docs", "settlement");

    /** The real NYSE calendar, which is what US trades settle on. */
    private static final MarketCalendar US_CALENDAR = new MarketCalendar(Clock.systemUTC(), true);

    private SettlementFixture() {
    }

    /**
     * The days a venue settles on. US trades use Meridian's exchange calendar, so this check also pins that
     * calendar's holiday rules to the closures NYSE published. UK and EU trades use weekdays only, which
     * docs/settlement.md states as a known limitation.
     */
    public static Predicate<LocalDate> settlementDays(SettlementVenue venue) {
        if (venue == SettlementVenue.US) return US_CALENDAR::isTradingDay;
        return day -> day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY;
    }

    /** Cash the account opened with, by currency. */
    public static Map<String, BigDecimal> opening() {
        Map<String, BigDecimal> cash = new LinkedHashMap<>();
        for (Map<String, String> row : rows("opening.csv")) {
            cash.put(row.get("currency"), new BigDecimal(row.get("amount")));
        }
        return cash;
    }

    /**
     * Every fill in the example, with its settlement date worked out, preceded by the shares the account
     * already held. Those enter as zero-cost buys dated long before the history: they were paid for in cash
     * that settled, so no unsettled money stands behind them.
     */
    public static List<CashLedger.Fill> fills() {
        List<CashLedger.Fill> fills = new ArrayList<>();
        LocalDate longAgo = LocalDate.of(2020, 1, 2);
        long syntheticId = 0;
        for (Map<String, String> row : rows("holdings.csv")) {
            fills.add(new CashLedger.Fill(--syntheticId, row.get("symbol"), true,
                    new BigDecimal(row.get("quantity")), BigDecimal.ZERO, "USD", longAgo, longAgo));
        }
        for (Map<String, String> row : rows("trades.csv")) {
            LocalDate tradeDate = LocalDate.parse(row.get("trade_date"));
            SettlementVenue venue = SettlementVenue.valueOf(row.get("venue"));
            fills.add(new CashLedger.Fill(
                    Long.parseLong(row.get("order_id")),
                    row.get("symbol"),
                    "BUY".equals(row.get("side")),
                    new BigDecimal(row.get("quantity")),
                    new BigDecimal(row.get("amount")),
                    row.get("currency"),
                    tradeDate,
                    SettlementRules.settlementDate(venue, tradeDate, settlementDays(venue))));
        }
        return fills;
    }

    /** What the reference implementation says the example comes to. */
    public static Properties expected() {
        Properties properties = new Properties();
        Path file = FOLDER.resolve("expected.properties");
        try (Reader in = Files.newBufferedReader(file)) {
            properties.load(in);
        } catch (IOException e) {
            throw new IllegalStateException("missing fixture " + file.toAbsolutePath(), e);
        }
        return properties;
    }

    private static List<Map<String, String>> rows(String name) {
        Path file = FOLDER.resolve(name);
        List<String> lines;
        try {
            lines = Files.readAllLines(file).stream()
                    .filter(line -> !line.isBlank() && !line.startsWith("#")).toList();
        } catch (IOException e) {
            throw new IllegalStateException("missing fixture " + file.toAbsolutePath(), e);
        }
        String[] header = lines.get(0).split(",");
        List<Map<String, String>> rows = new ArrayList<>();
        for (String line : lines.subList(1, lines.size())) {
            String[] parts = line.split(",");
            Map<String, String> row = new LinkedHashMap<>();
            for (int i = 0; i < header.length; i++) row.put(header[i].trim(), parts[i].trim());
            rows.add(row);
        }
        return rows;
    }
}
