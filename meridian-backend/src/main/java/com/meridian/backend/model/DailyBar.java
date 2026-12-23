package com.meridian.backend.model;

import jakarta.persistence.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * One trading day of a ticker as the price feed reported it: the day's range, its close and, when
 * the provider gives one, its volume.
 *
 * <p>The range is what {@code price_history} cannot hold. Polling records the last traded price every
 * few minutes, and the highest and lowest of those samples is not the day's high and low — the whole
 * point of the spread estimator is that the true range carries the spread in it. Both providers
 * report the day's range with every quote, so it is kept here as it arrives.
 */
@Entity
@Table(name = "daily_bars", uniqueConstraints =
        @UniqueConstraint(name = "uq_daily_bars_ticker_day", columnNames = {"ticker_id", "trading_day"}))
public class DailyBar {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ticker_id", nullable = false)
    private Ticker ticker;

    @Column(name = "trading_day", nullable = false)
    private LocalDate tradingDay;

    @Column(nullable = false, precision = 14, scale = 4)
    private BigDecimal high;

    @Column(nullable = false, precision = 14, scale = 4)
    private BigDecimal low;

    @Column(name = "close_price", nullable = false, precision = 14, scale = 4)
    private BigDecimal closePrice;

    /** Null when the provider reports no volume; the impact model then leaves the size term out. */
    @Column
    private Long volume;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected DailyBar() {
    }

    public DailyBar(Ticker ticker, LocalDate tradingDay, BigDecimal high, BigDecimal low, BigDecimal closePrice,
                    Long volume, Instant updatedAt) {
        this.ticker = ticker;
        this.tradingDay = tradingDay;
        this.high = high;
        this.low = low;
        this.closePrice = closePrice;
        this.volume = volume;
        this.updatedAt = updatedAt;
    }

    public Long getId() {
        return id;
    }

    public Ticker getTicker() {
        return ticker;
    }

    public LocalDate getTradingDay() {
        return tradingDay;
    }

    public BigDecimal getHigh() {
        return high;
    }

    public void setHigh(BigDecimal high) {
        this.high = high;
    }

    public BigDecimal getLow() {
        return low;
    }

    public void setLow(BigDecimal low) {
        this.low = low;
    }

    public BigDecimal getClosePrice() {
        return closePrice;
    }

    public void setClosePrice(BigDecimal closePrice) {
        this.closePrice = closePrice;
    }

    public Long getVolume() {
        return volume;
    }

    public void setVolume(Long volume) {
        this.volume = volume;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
