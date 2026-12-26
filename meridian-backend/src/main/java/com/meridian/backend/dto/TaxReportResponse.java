package com.meridian.backend.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

// One UK tax year's capital gains, in pounds. `years` are the ones that can be asked for, newest first. `allowance`,
// `taxable`, the rates and both taxes are null for a year whose rates the server doesn't know. The two taxes are what
// would be due if every pound fell in the basic or the higher band: Meridian doesn't know the user's income.
// `estimatedRates` counts orders with no exchange rate of their own, which use today's.
public record TaxReportResponse(String year, List<String> years, LocalDate from, LocalDate to,
                                BigDecimal proceeds, BigDecimal gains, BigDecimal losses, BigDecimal net,
                                BigDecimal allowance, BigDecimal taxable, BigDecimal basicRate, BigDecimal higherRate,
                                BigDecimal basicTax, BigDecimal higherTax,
                                List<Sale> sales, List<BuyBack> buyBacks, int estimatedRates) {

    // Everything sold of one stock on one day. `costs` includes `fee`, and gain = proceeds - costs.
    public record Sale(String symbol, String name, LocalDate date, BigDecimal quantity, BigDecimal proceeds,
                       BigDecimal costs, BigDecimal fee, BigDecimal gain, List<Match> matches) {
    }

    // `rule` is SAME_DAY, THIRTY_DAYS or POOL; `boughtOn` is null for the pool.
    public record Match(String rule, LocalDate boughtOn, BigDecimal quantity, BigDecimal cost) {
    }

    // Buying up to `quantity` of the stock on or before `until` would change the gain on what was sold on `soldOn`.
    public record BuyBack(String symbol, LocalDate soldOn, LocalDate until, BigDecimal quantity) {
    }
}
