CREATE TABLE game_rounds (
    id UUID PRIMARY KEY,
    player_id UUID NOT NULL,
    game_id VARCHAR(64) NOT NULL CHECK (game_id ~ '^[a-z0-9][a-z0-9-]{0,63}$'),
    client_idempotency_key VARCHAR(128) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL CHECK (status IN (
        'INITIATED',
        'WAGER_UNKNOWN',
        'PAYOUT_PENDING',
        'SETTLED',
        'FAILED',
        'RECONCILIATION_REQUIRED'
    )),
    coin_value_minor BIGINT NOT NULL,
    total_bet_minor BIGINT NOT NULL,
    total_win_minor BIGINT,
    math_model_id VARCHAR(64),
    math_version VARCHAR(32),
    math_hash CHAR(64),
    steps JSONB,
    balance_after_wager_minor BIGINT,
    balance_after_payout_minor BIGINT,
    failure_code VARCHAR(64),
    failure_http_status INTEGER,
    attempt_count INTEGER NOT NULL DEFAULT 0,
    next_retry_at TIMESTAMPTZ,
    locked_until TIMESTAMPTZ,
    lease_owner VARCHAR(128),
    lease_token UUID,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    settled_at TIMESTAMPTZ,
    CONSTRAINT ck_game_rounds_bet_positive
        CHECK (total_bet_minor > 0 AND coin_value_minor > 0),
    CONSTRAINT ck_game_rounds_total_win_non_negative
        CHECK (total_win_minor IS NULL OR total_win_minor >= 0),
    CONSTRAINT ck_game_rounds_balance_after_wager_non_negative
        CHECK (balance_after_wager_minor IS NULL OR balance_after_wager_minor >= 0),
    CONSTRAINT ck_game_rounds_balance_after_payout_non_negative
        CHECK (balance_after_payout_minor IS NULL OR balance_after_payout_minor >= 0),
    CONSTRAINT ck_game_rounds_steps_array
        CHECK (steps IS NULL OR jsonb_typeof(steps) = 'array'),
    CONSTRAINT ck_game_rounds_next_retry_at_required
        CHECK (status NOT IN ('WAGER_UNKNOWN', 'PAYOUT_PENDING') OR next_retry_at IS NOT NULL),
    CONSTRAINT ck_game_rounds_next_retry_at_cleared
        CHECK (status IN ('WAGER_UNKNOWN', 'PAYOUT_PENDING') OR next_retry_at IS NULL),
    CONSTRAINT ck_game_rounds_lease_all_or_nothing
        CHECK ((locked_until IS NULL) = (lease_owner IS NULL)
           AND (locked_until IS NULL) = (lease_token IS NULL)),
    CONSTRAINT ck_game_rounds_initiated_inflight_marker
        CHECK (status <> 'INITIATED' OR (locked_until IS NOT NULL
                                     AND lease_owner IS NOT NULL
                                     AND lease_token IS NOT NULL))
);

-- client idempotency identity (any status, insert-once)
CREATE UNIQUE INDEX uq_game_rounds_player_game_idempotency
    ON game_rounds (player_id, game_id, client_idempotency_key);

-- positive-allowlist active-round lock: at most one active round per (player, game).
-- SETTLED / FAILED / RECONCILIATION_REQUIRED are deliberately excluded.
CREATE UNIQUE INDEX uq_game_rounds_active_round
    ON game_rounds (player_id, game_id)
    WHERE status IN ('INITIATED', 'WAGER_UNKNOWN', 'PAYOUT_PENDING');

-- sweeper due-scan (partial, only unresolved retryable rows)
CREATE INDEX idx_game_rounds_sweeper_due
    ON game_rounds (next_retry_at, locked_until, id)
    WHERE status IN ('WAGER_UNKNOWN', 'PAYOUT_PENDING');

-- stale-INITIATED recovery scan
CREATE INDEX idx_game_rounds_stale_initiated
    ON game_rounds (locked_until, id)
    WHERE status = 'INITIATED';

-- recovery + ownership reads
CREATE INDEX idx_game_rounds_player_game_created
    ON game_rounds (player_id, game_id, created_at DESC);

-- Least-privilege runtime role: DML only on the one owned table, no DDL, no Flyway history access.
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE game_rounds TO slot_engine_app;
