CREATE TABLE players (
    id UUID PRIMARY KEY,
    first_name VARCHAR(64) NOT NULL,
    last_name VARCHAR(64) NOT NULL,
    date_of_birth DATE NOT NULL,
    address_line1 VARCHAR(128) NOT NULL,
    city VARCHAR(64) NOT NULL,
    postcode VARCHAR(16) NOT NULL,
    country CHAR(2) NOT NULL,
    email VARCHAR(254) NOT NULL UNIQUE,
    username VARCHAR(32) NOT NULL UNIQUE,
    password_hash VARCHAR(100) NOT NULL,
    status VARCHAR(24) NOT NULL DEFAULT 'ACTIVE',
    failed_login_attempts INT NOT NULL DEFAULT 0,
    locked_until TIMESTAMPTZ,
    last_login_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL
);
CREATE UNIQUE INDEX uq_players_email_lower ON players (LOWER(email));
CREATE UNIQUE INDEX uq_players_username_lower ON players (LOWER(username));

CREATE TABLE refresh_tokens (
    id UUID PRIMARY KEY,
    player_id UUID NOT NULL REFERENCES players (id),
    token_hash VARCHAR(64) NOT NULL UNIQUE,
    family_id UUID NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_refresh_tokens_player_id ON refresh_tokens (player_id);
CREATE INDEX idx_refresh_tokens_family_id ON refresh_tokens (family_id);

CREATE TABLE self_exclusions (
    id UUID PRIMARY KEY,
    player_id UUID NOT NULL REFERENCES players (id),
    email_normalized VARCHAR(254) NOT NULL,
    identity_hash VARCHAR(64) NOT NULL,
    duration VARCHAR(24) NOT NULL,
    starts_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_self_exclusions_email ON self_exclusions (email_normalized);
CREATE INDEX idx_self_exclusions_identity_hash ON self_exclusions (identity_hash);
CREATE UNIQUE INDEX uq_self_exclusions_active_player ON self_exclusions (player_id) WHERE active = TRUE;

CREATE TABLE compliance_audit_logs (
    id UUID PRIMARY KEY,
    correlation_id VARCHAR(128) NOT NULL,
    check_type VARCHAR(32) NOT NULL,
    outcome VARCHAR(32) NOT NULL,
    player_id UUID REFERENCES players (id),
    created_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE wallets (
    id UUID PRIMARY KEY,
    player_id UUID NOT NULL UNIQUE REFERENCES players (id),
    balance NUMERIC(19, 2) NOT NULL DEFAULT 0.00 CHECK (balance >= 0),
    currency VARCHAR(16) NOT NULL DEFAULT 'PLAY',
    version BIGINT NOT NULL DEFAULT 0,
    updated_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE ledger_entries (
    id UUID PRIMARY KEY,
    wallet_id UUID NOT NULL REFERENCES wallets (id),
    type VARCHAR(24) NOT NULL,
    amount NUMERIC(19, 2) NOT NULL CHECK (amount > 0),
    balance_after NUMERIC(19, 2) NOT NULL CHECK (balance_after >= 0),
    idempotency_key VARCHAR(128) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    UNIQUE (wallet_id, idempotency_key)
);
CREATE INDEX idx_ledger_entries_wallet_created ON ledger_entries (wallet_id, created_at DESC);

CREATE TABLE idempotency_records (
    wallet_id UUID NOT NULL REFERENCES wallets (id),
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    response_status INT NOT NULL,
    response_body JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (wallet_id, idempotency_key)
);
CREATE INDEX idx_idempotency_records_expires_at ON idempotency_records (expires_at);
