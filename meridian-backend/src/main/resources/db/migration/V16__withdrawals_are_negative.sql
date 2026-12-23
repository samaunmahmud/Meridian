-- Amounts in the history are signed: money out is negative. Withdrawals made through /api/portfolio/withdraw were
-- stored as positive, so they looked like money coming in and the history didn't add up to the balance.
update transactions set amount = -amount where type = 'WITHDRAWAL' and amount > 0;
