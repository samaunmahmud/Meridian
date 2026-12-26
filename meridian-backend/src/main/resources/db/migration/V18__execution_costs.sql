-- What a market order costs beyond the last traded price: half the bid-ask spread, and the impact of
-- its own size. Both are estimated from the stock's daily high, low, close and volume, which the
-- price feed reports with every quote but which Meridian was throwing away: price_history keeps only
-- the last traded price of each poll, and a day's range cannot be recovered from that.
create table daily_bars (
    id          bigint auto_increment primary key,
    ticker_id   bigint not null,
    trading_day date   not null,
    high        decimal(14, 4) not null,
    low         decimal(14, 4) not null,
    close_price decimal(14, 4) not null,
    -- Shares traded that day. Alpha Vantage reports it; Finnhub's quote does not, so it can be null,
    -- and without it the impact of an order's size is left out rather than guessed.
    volume      bigint null,
    updated_at  datetime(6) not null,
    constraint uq_daily_bars_ticker_day unique (ticker_id, trading_day),
    constraint fk_daily_bars_ticker foreign key (ticker_id) references tickers (id)
);

-- What the screen showed when the order was placed, and the two parts of the gap between that and
-- the price it filled at. Null on orders placed before this existed, and on limit orders, which rest
-- in the book and so earn the spread instead of paying it.
alter table orders add column reference_price decimal(14, 4);
alter table orders add column spread_cost decimal(14, 4);
alter table orders add column impact_cost decimal(14, 4);
