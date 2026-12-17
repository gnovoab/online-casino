-- Additive Engine schema extensions for Slice 1 feed production (architecture §5).
-- V1 is the shipped baseline; this migration only adds columns/constraints/indexes.
-- No casino/player/bet/wallet concepts.

ALTER TABLE leagues ADD COLUMN code VARCHAR(64);
UPDATE leagues SET code = 'virtual-league-s1' WHERE code IS NULL;
ALTER TABLE leagues ALTER COLUMN code SET NOT NULL;
ALTER TABLE leagues ADD CONSTRAINT uq_leagues_code UNIQUE (code);
CREATE UNIQUE INDEX uq_leagues_single_active ON leagues (status) WHERE status = 'ACTIVE';

ALTER TABLE matches ADD COLUMN competition_id VARCHAR(64);
UPDATE matches SET competition_id = 'virtual-league-s1' WHERE competition_id IS NULL;
ALTER TABLE matches ALTER COLUMN competition_id SET NOT NULL;
ALTER TABLE matches ADD COLUMN competition_name VARCHAR(128);
UPDATE matches
SET competition_name = 'Virtual Soccer League — Slice 1'
WHERE competition_name IS NULL;
ALTER TABLE matches ALTER COLUMN competition_name SET NOT NULL;
CREATE INDEX idx_matches_state_kickoff ON matches (state, scheduled_kickoff);

ALTER TABLE markets ADD COLUMN display_order INTEGER NOT NULL DEFAULT 0;
ALTER TABLE selections ADD COLUMN display_order INTEGER NOT NULL DEFAULT 0;
