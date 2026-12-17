-- Football Sportsbook baseline schema (architecture §6.2).
-- Owned exclusively by the online-casino Sportsbook; no cross-database foreign keys.

CREATE TABLE matches (
    series_id VARCHAR(64) PRIMARY KEY,
    competition_id VARCHAR(64) NOT NULL,
    home_team VARCHAR(128) NOT NULL,
    away_team VARCHAR(128) NOT NULL,
    kickoff_at TIMESTAMPTZ NOT NULL,
    last_applied_sequence BIGINT NOT NULL DEFAULT 0 CHECK (last_applied_sequence >= 0),
    quarantined BOOLEAN NOT NULL DEFAULT FALSE,
    quarantine_reason VARCHAR(64),
    quarantined_at TIMESTAMPTZ,
    replay_state VARCHAR(16) NOT NULL DEFAULT 'NONE'
        CHECK (replay_state IN ('NONE', 'REQUESTED', 'IN_PROGRESS')),
    replay_requested_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CHECK (quarantined OR (quarantine_reason IS NULL
        AND quarantined_at IS NULL AND replay_state = 'NONE'))
);
CREATE INDEX idx_matches_quarantine_replay ON matches (quarantined, replay_state);

CREATE TABLE market_selections (
    id UUID PRIMARY KEY,
    series_id VARCHAR(64) NOT NULL REFERENCES matches (series_id),
    market_id VARCHAR(64) NOT NULL,
    selection_code VARCHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('OPEN', 'SUSPENDED', 'CLOSED')),
    odds_value NUMERIC(12, 4) NOT NULL CHECK (odds_value > 0),
    odds_version BIGINT NOT NULL CHECK (odds_version >= 1),
    valid_until TIMESTAMPTZ NOT NULL,
    last_feed_sequence BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    UNIQUE (series_id, market_id, selection_code)
);
CREATE INDEX idx_market_selections_series ON market_selections (series_id);

-- Insert-once, append-only: presence closes the selection irreversibly (REQ-FB-010/REQ-FB-021).
CREATE TABLE selection_results (
    selection_id UUID PRIMARY KEY REFERENCES market_selections (id),
    result VARCHAR(8) NOT NULL CHECK (result IN ('WON', 'LOST', 'VOID')),
    partial BOOLEAN NOT NULL DEFAULT FALSE,
    recorded_at TIMESTAMPTZ NOT NULL,
    sequence_number BIGINT NOT NULL,
    message_id UUID NOT NULL UNIQUE
);

CREATE TABLE bets (
    id UUID PRIMARY KEY,
    player_id UUID NOT NULL,
    series_id VARCHAR(64) NOT NULL REFERENCES matches (series_id),
    selection_id UUID NOT NULL REFERENCES market_selections (id),
    market_id VARCHAR(64) NOT NULL,
    selection_code VARCHAR(64) NOT NULL,
    stake NUMERIC(19, 2) NOT NULL CHECK (stake >= 0.01),
    accepted_odds NUMERIC(12, 4) NOT NULL CHECK (accepted_odds > 0),
    odds_version BIGINT NOT NULL,
    expected_odds NUMERIC(12, 4) NOT NULL CHECK (expected_odds > 0),
    client_idempotency_key VARCHAR(128) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    status VARCHAR(40) NOT NULL CHECK (status IN (
        'PENDING_WAGER', 'WAGER_UNKNOWN', 'OPEN', 'FAILED',
        'REJECTED_REFUND_PENDING', 'REJECTED_REFUNDED',
        'SETTLED_WIN_PAYOUT_PENDING', 'SETTLED_WON', 'SETTLED_LOST',
        'SETTLED_VOID_REFUND_PENDING', 'SETTLED_VOID', 'RECONCILIATION_REQUIRED')),
    failure_code VARCHAR(64),
    failure_http_status INTEGER,
    wager_transaction_id UUID,
    wager_balance_after NUMERIC(19, 2),
    payout_amount NUMERIC(19, 2),
    finalize_deadline TIMESTAMPTZ NOT NULL,
    placement_lease_owner VARCHAR(128),
    placement_lease_token UUID,
    placement_lease_expires_at TIMESTAMPTZ,
    reconcile_next_at TIMESTAMPTZ,
    reconcile_attempts INTEGER NOT NULL DEFAULT 0,
    reconcile_lease_owner VARCHAR(128),
    reconcile_lease_token UUID,
    reconcile_locked_until TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    UNIQUE (player_id, client_idempotency_key),
    CHECK ((placement_lease_expires_at IS NULL) = (placement_lease_owner IS NULL)
        AND (placement_lease_expires_at IS NULL) = (placement_lease_token IS NULL)),
    CHECK ((reconcile_locked_until IS NULL) = (reconcile_lease_owner IS NULL)
        AND (reconcile_locked_until IS NULL) = (reconcile_lease_token IS NULL))
);
CREATE INDEX idx_bets_wager_unknown_sweeper
    ON bets (status, reconcile_next_at, reconcile_locked_until);
CREATE INDEX idx_bets_stale_placement ON bets (status, placement_lease_expires_at);
CREATE INDEX idx_bets_series_status ON bets (series_id, status);
CREATE INDEX idx_bets_selection_status ON bets (selection_id, status);

CREATE TABLE settlement_outbox (
    id UUID PRIMARY KEY,
    bet_id UUID NOT NULL UNIQUE REFERENCES bets (id),
    player_id UUID NOT NULL,
    operation VARCHAR(16) NOT NULL CHECK (operation IN ('PAYOUT', 'REFUND')),
    refund_reason VARCHAR(24) CHECK (refund_reason IS NULL OR refund_reason IN ('VOID', 'REJECTED_WAGER')),
    amount NUMERIC(19, 2) NOT NULL CHECK (amount >= 0.01),
    idempotency_key VARCHAR(128) NOT NULL,
    status VARCHAR(24) NOT NULL CHECK (status IN (
        'PENDING', 'IN_FLIGHT', 'DONE', 'RECONCILIATION_REQUIRED')),
    attempt_count INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL,
    locked_until TIMESTAMPTZ,
    lease_owner VARCHAR(128),
    lease_token UUID,
    last_error_code VARCHAR(64),
    trace_parent VARCHAR(64),
    trace_state VARCHAR(256),
    correlation_id VARCHAR(128),
    created_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    CHECK ((operation = 'REFUND') = (refund_reason IS NOT NULL)),
    CHECK ((locked_until IS NULL) = (lease_owner IS NULL)
        AND (locked_until IS NULL) = (lease_token IS NULL))
);
CREATE INDEX idx_settlement_outbox_due
    ON settlement_outbox (status, next_attempt_at, locked_until, id);

CREATE TABLE processed_feed_messages (
    message_id UUID PRIMARY KEY,
    series_id VARCHAR(128) NOT NULL,
    sequence_number BIGINT,
    partition INTEGER,
    kafka_offset BIGINT,
    processed_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE quarantine_buffer (
    id BIGSERIAL PRIMARY KEY,
    topic VARCHAR(128) NOT NULL,
    partition INTEGER NOT NULL,
    kafka_offset BIGINT NOT NULL,
    series_id VARCHAR(64) NOT NULL,
    message_id UUID,
    sequence_number BIGINT,
    schema_version INTEGER,
    payload BYTEA NOT NULL,
    headers JSONB NOT NULL DEFAULT '{}'::jsonb,
    error_code VARCHAR(64),
    is_quarantine_trigger BOOLEAN NOT NULL DEFAULT FALSE,
    dlq_published_at TIMESTAMPTZ,
    received_at TIMESTAMPTZ NOT NULL,
    applied_at TIMESTAMPTZ,
    replayed_at TIMESTAMPTZ,
    replay_outcome VARCHAR(24)
        CHECK (replay_outcome IS NULL OR replay_outcome IN ('APPLIED', 'FENCED', 'FAILED')),
    UNIQUE (topic, partition, kafka_offset)
);
CREATE INDEX idx_quarantine_buffer_series_order
    ON quarantine_buffer (series_id, partition, kafka_offset);
CREATE INDEX idx_quarantine_buffer_dlq_pending
    ON quarantine_buffer (is_quarantine_trigger, dlq_published_at)
    WHERE is_quarantine_trigger AND dlq_published_at IS NULL;

-- Append-only markers/results: the runtime DML role may insert and read, never update/delete.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'football_sportsbook_app') THEN
        REVOKE UPDATE, DELETE ON selection_results FROM football_sportsbook_app;
        REVOKE UPDATE, DELETE ON processed_feed_messages FROM football_sportsbook_app;
    END IF;
END $$;
