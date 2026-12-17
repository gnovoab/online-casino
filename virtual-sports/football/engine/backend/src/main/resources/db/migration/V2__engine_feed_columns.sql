-- Additive Engine schema extensions for Slice 1 feed production (architecture §5).
-- V1 is the shipped baseline; this migration only adds columns/constraints/indexes.
-- No casino/player/bet/wallet concepts.

ALTER TABLE leagues ADD COLUMN code VARCHAR(64);

-- Normalize legacy V1 rows before enforcing the single active Slice 1 league. The earliest
-- ACTIVE row (created_at, id) remains ACTIVE; duplicate ACTIVE rows become INACTIVE so the
-- single-active unique index cannot fail on seeded V1 data.
WITH ranked_active AS (
    SELECT id, ROW_NUMBER() OVER (ORDER BY created_at, id) AS active_rank
    FROM leagues
    WHERE status = 'ACTIVE'
)
UPDATE leagues
SET status = 'INACTIVE'
FROM ranked_active
WHERE leagues.id = ranked_active.id
  AND ranked_active.active_rank > 1;

-- Backfill the single ACTIVE Slice 1 league with the reserved configured code; every other
-- legacy row (including INACTIVE-only databases) gets a deterministic unique legacy code so the
-- runtime LeagueService can create the active virtual-league-s1 league without conflict.
WITH ranked AS (
    SELECT id,
           ROW_NUMBER() OVER (
               ORDER BY CASE WHEN status = 'ACTIVE' THEN 0 ELSE 1 END, created_at, id
           ) AS league_rank
    FROM leagues
)
UPDATE leagues
SET code = CASE
    WHEN ranked.league_rank = 1 AND leagues.status = 'ACTIVE' THEN 'virtual-league-s1'
    ELSE 'legacy-league-' || replace(leagues.id::text, '-', '')
END
FROM ranked
WHERE leagues.id = ranked.id;

ALTER TABLE leagues ALTER COLUMN code SET NOT NULL;
ALTER TABLE leagues ADD CONSTRAINT uq_leagues_code UNIQUE (code);
CREATE UNIQUE INDEX uq_leagues_single_active ON leagues (status) WHERE status = 'ACTIVE';

ALTER TABLE matches ADD COLUMN competition_id VARCHAR(64);
UPDATE matches m
SET competition_id = l.code
FROM leagues l
WHERE m.league_id = l.id;
UPDATE matches SET competition_id = 'virtual-league-s1' WHERE competition_id IS NULL;
ALTER TABLE matches ALTER COLUMN competition_id SET NOT NULL;
ALTER TABLE matches ADD COLUMN competition_name VARCHAR(128);
UPDATE matches m
SET competition_name = l.name
FROM leagues l
WHERE m.league_id = l.id;
UPDATE matches
SET competition_name = 'Virtual Soccer League — Slice 1'
WHERE competition_name IS NULL;
ALTER TABLE matches ALTER COLUMN competition_name SET NOT NULL;
CREATE INDEX idx_matches_state_kickoff ON matches (state, scheduled_kickoff);

ALTER TABLE markets ADD COLUMN display_order INTEGER NOT NULL DEFAULT 0;
ALTER TABLE selections ADD COLUMN display_order INTEGER NOT NULL DEFAULT 0;
