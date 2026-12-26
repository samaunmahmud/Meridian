package com.meridian.backend.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

// Whether every stored balance equals what its history adds up to. `entriesChecked` counts transactions and filled orders.
public record BooksCheckResponse(boolean balanced, long entriesChecked, List<Difference> differences, Instant checkedAt) {

    // `recorded` is what is stored, `expected` what the history says it should be.
    public record Difference(String item, BigDecimal recorded, BigDecimal expected) {
    }
}
