CREATE TABLE payments (
    id                  UUID            PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id             UUID            NOT NULL,
    account_id          UUID            NOT NULL REFERENCES accounts(id),
    recipient_iban      VARCHAR(34)     NOT NULL,
    amount              DECIMAL(19, 4)  NOT NULL CHECK (amount > 0),
    currency            VARCHAR(3)      NOT NULL,
    status              VARCHAR(20)     NOT NULL CHECK (status IN ('PENDING', 'COMPLETED', 'REFUNDED')),
    refusal_reason      TEXT,
    idempotency_key     UUID            NOT NULL,
    attempts            INT             NOT NULL DEFAULT 0,
    next_attempt_at     TIMESTAMPTZ     NOT NULL,
    created_at          TIMESTAMP       NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMP       NOT NULL DEFAULT NOW(),

    UNIQUE (user_id, idempotency_key)
);

CREATE INDEX idx_payments_account ON payments(account_id);
-- Only the payments still waiting for the bank, so the index stays small
CREATE INDEX idx_payments_due ON payments(next_attempt_at) WHERE status = 'PENDING';
