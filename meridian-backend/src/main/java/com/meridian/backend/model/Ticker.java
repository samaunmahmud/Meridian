package com.meridian.backend.model;

import jakarta.persistence.*;
import org.hibernate.annotations.ColumnDefault;

import java.time.Instant;

@Entity
@Table(name = "tickers")
public class Ticker {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String symbol;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String exchange;

    @Enumerated(EnumType.STRING)
    @Column(name = "asset_type", nullable = false)
    private AssetType assetType;

    // When the market data provider was last asked for this ticker's dividends (null: never).
    @Column(name = "dividends_checked_at")
    private Instant dividendsCheckedAt;

    // A basket rather than a company: an ETF, an index fund. Only the look-through reads this; it
    // deliberately does not affect market hours, polling or dividends, all of which treat a fund
    // exactly as they treat a share, which is what it is from their point of view.
    @Column(name = "is_fund", nullable = false)
    @ColumnDefault("0")
    private boolean fund = false;

    public Ticker() {
    }

    public Ticker(String symbol, String name, String exchange) {
        this(symbol, name, exchange, AssetType.STOCK);
    }

    public Ticker(String symbol, String name, String exchange, AssetType assetType) {
        this.symbol = symbol;
        this.name = name;
        this.exchange = exchange;
        this.assetType = assetType;
    }

    public Long getId() {
        return id;
    }

    public boolean isFund() {
        return fund;
    }

    public void setFund(boolean fund) {
        this.fund = fund;
    }

    public String getSymbol() {
        return symbol;
    }

    public void setSymbol(String symbol) {
        this.symbol = symbol;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getExchange() {
        return exchange;
    }

    public void setExchange(String exchange) {
        this.exchange = exchange;
    }

    public AssetType getAssetType() {
        return assetType;
    }

    public void setAssetType(AssetType assetType) {
        this.assetType = assetType;
    }

    public Instant getDividendsCheckedAt() {
        return dividendsCheckedAt;
    }

    public void setDividendsCheckedAt(Instant dividendsCheckedAt) {
        this.dividendsCheckedAt = dividendsCheckedAt;
    }
}
