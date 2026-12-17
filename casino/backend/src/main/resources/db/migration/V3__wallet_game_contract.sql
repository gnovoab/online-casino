-- V3__wallet_game_contract.sql
-- ADR-006: Game wallet contract (WAGER/PAYOUT) + permanent ledger-level deduplication.
-- Preserves V2 behavior for DEPOSIT/WITHDRAWAL (expired >24h keys may reuse idempotency_key).

ALTER TABLE ledger_entries
    ADD COLUMN external_reference_id VARCHAR(128),
    ADD COLUMN game_id VARCHAR(64);

ALTER TABLE ledger_entries
    ADD CONSTRAINT ledger_entries_type_check
        CHECK (type IN ('DEPOSIT', 'WITHDRAWAL', 'WAGER', 'PAYOUT'));

ALTER TABLE ledger_entries
    ADD CONSTRAINT ledger_entries_game_fields_check
        CHECK (
            (type IN ('DEPOSIT', 'WITHDRAWAL')
                AND external_reference_id IS NULL
                AND game_id IS NULL)
            OR
            (type IN ('WAGER', 'PAYOUT')
                AND external_reference_id IS NOT NULL
                AND LENGTH(TRIM(external_reference_id)) >= 1
                AND game_id IS NOT NULL
                AND LENGTH(TRIM(game_id)) >= 1)
        );