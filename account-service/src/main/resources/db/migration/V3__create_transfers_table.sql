CREATE TABLE transfers (
    id                  UUID            PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id             UUID            NOT NULL,
    from_account_id     UUID            NOT NULL REFERENCES accounts(id),
    to_account_id       UUID            NOT NULL REFERENCES accounts(id),
    amount              DECIMAL(19, 4)  NOT NULL CHECK (amount > 0),
    currency            VARCHAR(3)      NOT NULL,
    idempotency_key     UUID            NOT NULL,
    created_at          TIMESTAMP       NOT NULL DEFAULT NOW(),

    CHECK (from_account_id <> to_account_id),
    -- Last line of defence: one key can never move money twice
    UNIQUE (user_id, idempotency_key)
);

CREATE INDEX idx_transfers_from_account ON transfers(from_account_id);
CREATE INDEX idx_transfers_to_account ON transfers(to_account_id);
