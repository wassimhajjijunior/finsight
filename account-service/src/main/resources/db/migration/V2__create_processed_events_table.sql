-- Events already added to a balance. Kafka can deliver an event twice,
-- and adding the same amount twice would make the balance wrong.
CREATE TABLE processed_events (
    event_id        VARCHAR(255) PRIMARY KEY,
    processed_at    TIMESTAMP    NOT NULL DEFAULT NOW()
);
