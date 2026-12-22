-- A take-profit and a stop-loss on the same shares: when one fills or is cancelled, so is the other.
alter table orders add column linked_order_id bigint;
-- On a buy: the exits to place for the shares once it fills.
alter table orders add column take_profit_price decimal(14,4);
alter table orders add column stop_loss_price decimal(14,4);
