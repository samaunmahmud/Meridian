package com.meridian.backend.service;

import com.meridian.backend.exception.InvalidRequestException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Month;
import java.util.Map;

/** A UK tax year, 6 April to 5 April, written as "2026-27". */
record TaxYear(int start) implements Comparable<TaxYear> {

    /** The tax-free allowance in pounds and the two rates in percent. */
    record Rates(BigDecimal allowance, BigDecimal basic, BigDecimal higher) {
    }

    // https://www.gov.uk/guidance/capital-gains-tax-rates-and-allowances (read 23 December 2026). Add a line each April:
    // a year that isn't here still shows its gains, but no allowance and no tax.
    private static final Map<Integer, Rates> RATES = Map.of(
            2025, new Rates(new BigDecimal("3000"), new BigDecimal("18"), new BigDecimal("24")),
            2026, new Rates(new BigDecimal("3000"), new BigDecimal("18"), new BigDecimal("24")));

    static TaxYear of(LocalDate date) {
        return new TaxYear(date.isBefore(LocalDate.of(date.getYear(), Month.APRIL, 6)) ? date.getYear() - 1 : date.getYear());
    }

    static TaxYear parse(String label) {
        if (label.matches("\\d{4}-\\d{2}")) {
            TaxYear year = new TaxYear(Integer.parseInt(label.substring(0, 4)));
            if (year.label().equals(label)) return year;
        }
        throw new InvalidRequestException("A tax year looks like 2026-27");
    }

    String label() {
        return "%d-%02d".formatted(start, (start + 1) % 100);
    }

    LocalDate from() {
        return LocalDate.of(start, Month.APRIL, 6);
    }

    LocalDate to() {
        return LocalDate.of(start + 1, Month.APRIL, 5);
    }

    boolean contains(LocalDate date) {
        return of(date).equals(this);
    }

    /** Null when the year's rates aren't known here. */
    Rates rates() {
        return RATES.get(start);
    }

    @Override
    public int compareTo(TaxYear other) {
        return Integer.compare(start, other.start);
    }
}
