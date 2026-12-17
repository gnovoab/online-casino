-- Slice 1 Sportsbook additive migration (architecture §6.2, §6.3.2, #129).
-- V1 remains intact; this migration adds display names carried by FIXTURE/ODDS
-- events, fenced replay lease columns for QuarantineReplayWorker, and relaxes
-- selection_results.message_id uniqueness so one RESULT event may close multiple
-- selections of the same match.

ALTER TABLE matches
    ADD COLUMN competition_name VARCHAR(128) NOT NULL DEFAULT 'Unknown competition';
ALTER TABLE matches
    ADD COLUMN replay_lease_owner VARCHAR(128);
ALTER TABLE matches
    ADD COLUMN replay_lease_token UUID;
ALTER TABLE matches
    ADD COLUMN replay_lease_expires_at TIMESTAMPTZ;
ALTER TABLE matches
    ADD CONSTRAINT matches_replay_lease_all_or_none CHECK (
        (replay_lease_expires_at IS NULL) = (replay_lease_owner IS NULL)
        AND (replay_lease_expires_at IS NULL) = (replay_lease_token IS NULL)
    );
CREATE INDEX idx_matches_replay_lease
    ON matches (quarantined, replay_state, replay_lease_expires_at);

ALTER TABLE market_selections
    ADD COLUMN market_name VARCHAR(128) NOT NULL DEFAULT '';

-- A single RESULT event carries outcomes for multiple selections, so message_id
-- identifies the event and is indexed rather than unique per selection row.
ALTER TABLE selection_results
    DROP CONSTRAINT selection_results_message_id_key;
CREATE INDEX idx_selection_results_message ON selection_results (message_id);
