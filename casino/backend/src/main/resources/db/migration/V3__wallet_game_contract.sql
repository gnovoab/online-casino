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

-- Permanent deduplication for game ledger rows (immune to 24h idempotency_records purge)
-- AND fast O(log N) lookup for PAYOUT prior-WAGER verification. The partial predicate keeps
-- DEPOSIT/WITHDRAWAL rows out of the index so V2 expired-key reuse semantics stay intact.
CREATE UNIQUE INDEX uq_ledger_entries_wallet_ext_ref_type
    ON ledger_entries (wallet_id, external_reference_id, type)
    WHERE external_reference_id IS NOT NULL;
