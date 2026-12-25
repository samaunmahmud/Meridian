-- What is inside a fund, so a portfolio can be read through its funds instead of at the level of the
-- things the holder happened to buy. Someone holding a broad index fund and the three shares they
-- liked usually owns those three twice, and the position list cannot show it.
--
-- Deliberately empty. Constituent lists are licensed data with a publication date, and Meridian has
-- no provider for them, so shipping a seeded table would mean shipping numbers nobody can source or
-- date. Load the table and the look-through sharpens; leave it empty and the API says plainly how
-- much of the portfolio it cannot see into, which is the honest answer rather than a flattering one.
-- Whether a ticker is a basket rather than a company. It is not an asset type: a fund trades on an
-- exchange, pays dividends and keeps stock market hours, so making it a third AssetType would have
-- changed polling, the market calendar and the dividend scheduler to buy one fact. A fund with no
-- constituents loaded still matters -- it is money the look-through cannot see into, and without
-- this flag it would be counted as a single company and quietly reported as a concentrated bet.
-- Added with a default so the rows already in the table get a value, then stripped of it: Hibernate
-- declares no default for the field, and MySqlMigrationTest compares the two schemas column by
-- column, so a default left behind here is drift.
alter table tickers add column is_fund bit not null default 0;
alter table tickers alter column is_fund drop default;

create table fund_constituents (
    id           bigint auto_increment primary key,
    -- The fund, and the company inside it. Both are tickers: a fund that is itself held inside
    -- another fund is not followed, because one level is all the published data supports.
    fund_id      bigint not null,
    holding_id   bigint not null,
    -- The company's share of the fund, 0 to 1. Six places because a long tail of an index runs to
    -- single basis points and rounding them to four would quietly lose the tail altogether.
    weight       decimal(9, 6) not null,
    -- The date the provider published this list. Weights move daily; a figure with no date attached
    -- cannot be judged, so this is not nullable.
    as_of        date   not null,
    -- Where it came from, for the person reading the screen: "iShares daily holdings", say.
    source       varchar(120) not null,
    updated_at   datetime(6)  not null,
    constraint uq_fund_constituents unique (fund_id, holding_id, as_of),
    constraint fk_fund_constituents_fund    foreign key (fund_id)    references tickers (id),
    constraint fk_fund_constituents_holding foreign key (holding_id) references tickers (id)
);

create index idx_fund_constituents_fund_as_of on fund_constituents (fund_id, as_of);
