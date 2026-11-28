CREATE TABLE outbox_events (
    id UUID PRIMARY KEY,
    enrollment_id UUID NOT NULL,
    payload TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    published_at TIMESTAMPTZ
);

CREATE INDEX idx_outbox_events_pending
    ON outbox_events (created_at, id)
    WHERE published_at IS NULL;