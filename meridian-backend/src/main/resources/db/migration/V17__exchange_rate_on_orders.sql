-- US dollars for one pound when the order filled. UK tax is worked out in pounds at the rate of each trade's day, and
-- fx_rates only keeps the latest one. Orders filled before this column existed have none.
alter table orders add column usd_per_gbp decimal(18,8);
