package com.meridian.backend.model;

import jakarta.persistence.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * One company inside a fund, as a share of that fund on a stated date.
 *
 * <p>Rows for a fund are never assumed to add up to 1. Published lists are usually the top holdings
 * only, and the part that is missing is the whole difficulty of reading a portfolio through its
 * funds: see {@code LookThrough}, which carries it through the arithmetic rather than rounding it
 * away.
 */
@Entity
@Table(
        name = "fund_constituents",
        uniqueConstraints = @UniqueConstraint(columnNames = {"fund_id", "holding_id", "as_of"}),
        // Every read is "this fund, on this date", and the unique constraint leads with fund_id and
        // holding_id, so it cannot serve one. Declared here as well as in the migration because
        // MySqlMigrationTest compares the two schemas and an index in only one of them is a drift.
        indexes = @Index(name = "idx_fund_constituents_fund_as_of", columnList = "fund_id, as_of")
)
public class FundConstituent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "fund_id", nullable = false)
    private Ticker fund;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "holding_id", nullable = false)
    private Ticker holding;

    @Column(nullable = false, precision = 9, scale = 6)
    private BigDecimal weight;

    @Column(name = "as_of", nullable = false)
    private LocalDate asOf;

    @Column(nullable = false, length = 120)
    private String source;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public FundConstituent() {
    }

    public FundConstituent(Ticker fund, Ticker holding, BigDecimal weight, LocalDate asOf, String source, Instant updatedAt) {
        this.fund = fund;
        this.holding = holding;
        this.weight = weight;
        this.asOf = asOf;
        this.source = source;
        this.updatedAt = updatedAt;
    }

    public Long getId() {
        return id;
    }

    public Ticker getFund() {
        return fund;
    }

    public Ticker getHolding() {
        return holding;
    }

    public BigDecimal getWeight() {
        return weight;
    }

    public LocalDate getAsOf() {
        return asOf;
    }

    public String getSource() {
        return source;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setWeight(BigDecimal weight) {
        this.weight = weight;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
