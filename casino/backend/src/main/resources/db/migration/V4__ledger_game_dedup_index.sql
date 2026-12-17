-- V4__ledger_game_dedup_index.sql
-- Permanent deduplication for game ledger rows (immune to 24h idempotency_records purge)
-- AND fast O(log N) lookup for PAYOUT prior-WAGER verification.
-- Non-CONCURRENTLY for test compatibility; production can use CONCURRENTLY via manual migration.

CREATE UNIQUE INDEX uq_ledger_entries_wallet_ext_ref_type
    ON ledger_entries (wallet_id, external_reference_id, type)
    WHERE external_reference_id IS NOT NULL;