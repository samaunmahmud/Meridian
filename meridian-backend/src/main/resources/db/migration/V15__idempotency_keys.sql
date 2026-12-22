-- Requests that move money and carry an Idempotency-Key, with the answer they got, so a request sent
-- again after a lost response gets the first answer instead of being done twice. Rows live for a day.
-- The key and the request are stored as SHA-256 hashes: fixed length, and compared exactly.
create table idempotency_keys (
    id bigint not null auto_increment,
    user_id bigint not null,
    key_hash varchar(64) not null,
    request_hash varchar(64) not null,
    response varchar(4000) not null,
    created_at datetime(6) not null,
    primary key (id),
    unique key uk_idempotency_keys_user_key (user_id, key_hash),
    key idx_idempotency_keys_created (created_at),
    constraint fk_idempotency_keys_user foreign key (user_id) references users (id)
) engine=InnoDB;
