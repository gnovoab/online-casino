-- Football Feed Engine baseline schema (architecture §5.2).
-- Owned exclusively by the operator-agnostic Engine; no casino/player/bet/wallet concepts.

CREATE TABLE leagues (
    id UUID PRIMARY KEY,
    name VARCHAR(128) NOT NULL,
    season VARCHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE matches (
    series_id VARCHAR(64) PRIMARY KEY,
    league_id UUID NOT NULL REFERENCES leagues (id),
    home_team VARCHAR(128) NOT NULL,
    away_team VARCHAR(128) NOT NULL,
    scheduled_kickoff TIMESTAMPTZ NOT NULL,
    kickoff_at TIMESTAMPTZ NOT NULL,
    state VARCHAR(24) NOT NULL CHECK (state IN ('SCHEDULED', 'PRE_MATCH', 'CLOSED', 'SETTLED')),
    rng_seed VARCHAR(128) NOT NULL,
    last_sequence_number BIGINT NOT NULL DEFAULT 0 CHECK (last_sequence_number >= 0),
    lease_owner VARCHAR(128),
    lease_token UUID,
    lease_expires_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    UNIQUE (league_id, scheduled_kickoff),
    CHECK ((lease_expires_at IS NULL) = (lease_owner IS NULL)
        AND (lease_expires_at IS NULL) = (lease_token IS NULL))
);

CREATE TABLE markets (
    id UUID PRIMARY KEY,
    series_id VARCHAR(64) NOT NULL REFERENCES matches (series_id),
    market_code VARCHAR(64) NOT NULL,
    name VARCHAR(128) NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('OPEN', 'SUSPENDED', 'CLOSED')),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    UNIQUE (series_id, market_code)
);
CREATE INDEX idx_markets_series_id ON markets (series_id);

CREATE TABLE selections (
    id UUID PRIMARY KEY,
    market_id UUID NOT NULL REFERENCES markets (id),
    selection_code VARCHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('OPEN', 'SUSPENDED', 'CLOSED')),
    odds_value NUMERIC(12, 4) NOT NULL CHECK (odds_value > 0),
    odds_version BIGINT NOT NULL CHECK (odds_version >= 1),
    valid_until TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    UNIQUE (market_id, selection_code)
);
CREATE INDEX idx_selections_market_id ON selections (market_id);

-- Insert-once, append-only: presence closes the selection irreversibly (REQ-FB-010).
CREATE TABLE selection_results (
    selection_id UUID PRIMARY KEY REFERENCES selections (id),
    result VARCHAR(8) NOT NULL CHECK (result IN ('WON', 'LOST', 'VOID')),
    partial BOOLEAN NOT NULL DEFAULT FALSE,
    recorded_at TIMESTAMPTZ NOT NULL,
    sequence_number BIGINT NOT NULL,
    message_id UUID NOT NULL UNIQUE
);

CREATE TABLE outbox_events (
    id BIGSERIAL PRIMARY KEY,
    topic VARCHAR(128) NOT NULL,
    message_key VARCHAR(128) NOT NULL,
    series_id VARCHAR(64) NOT NULL,
    event_type VARCHAR(16) NOT NULL CHECK (event_type IN ('FIXTURE', 'ODDS', 'RESULT')),
    schema_version INTEGER NOT NULL,
    sequence_number BIGINT NOT NULL,
    message_id UUID NOT NULL UNIQUE,
    payload JSONB NOT NULL,
    headers JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL,
    published_at TIMESTAMPTZ,
    publish_attempts INTEGER NOT NULL DEFAULT 0,
    UNIQUE (series_id, sequence_number)
);
CREATE INDEX idx_outbox_events_unpublished ON outbox_events (id) WHERE published_at IS NULL;

-- Append-only results: the runtime DML role may insert and read, never update/delete.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'football_engine_app') THEN
        REVOKE UPDATE, DELETE ON selection_results FROM football_engine_app;
    END IF;
END $$;
