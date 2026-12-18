-- V4__wallet_refund_contract.sql
-- ADR-007: Dedicated REFUND ledger transaction type for VOID / REJECTED_WAGER stake returns.
-- Additive extension of V3 (ADR-006); preserves DEPOSIT/WITHDRAWAL/WAGER/PAYOUT rules and dedup.

ALTER TABLE ledger_entries
    ADD COLUMN refund_reason VARCHAR(24);

ALTER TABLE ledger_entries
    DROP CONSTRAINT ledger_entries_type_check;

ALTER TABLE ledger_entries
    ADD CONSTRAINT ledger_entries_type_check
        CHECK (type IN ('DEPOSIT', 'WITHDRAWAL', 'WAGER', 'PAYOUT', 'REFUND'));

-- PostgreSQL CHECK passes on NULL, so the REFUND branch requires an explicit IS NOT NULL guard.
ALTER TABLE ledger_entries
    DROP CONSTRAINT ledger_entries_game_fields_check;

ALTER TABLE ledger_entries
    ADD CONSTRAINT ledger_entries_game_fields_check
        CHECK (
            (type IN ('DEPOSIT', 'WITHDRAWAL')
                AND external_reference_id IS NULL
                AND game_id IS NULL
                AND refund_reason IS NULL)
            OR
            (type IN ('WAGER', 'PAYOUT')
                AND external_reference_id IS NOT NULL
                AND LENGTH(TRIM(external_reference_id)) >= 1
                AND game_id IS NOT NULL
                AND LENGTH(TRIM(game_id)) >= 1
                AND refund_reason IS NULL)
            OR
            (type = 'REFUND'
                AND external_reference_id IS NOT NULL
                AND LENGTH(TRIM(external_reference_id)) >= 1
                AND game_id IS NOT NULL
                AND LENGTH(TRIM(game_id)) >= 1
                AND refund_reason IS NOT NULL
                AND refund_reason IN ('VOID', 'REJECTED_WAGER'))
        );

ALTER TABLE ledger_entries
    ADD CONSTRAINT ledger_entries_refund_reason_check
        CHECK (refund_reason IS NULL OR refund_reason IN ('VOID', 'REJECTED_WAGER'));

-- At most one settlement credit (PAYOUT xor REFUND) per (wallet_id, external_reference_id).
-- Preserves uq_ledger_entries_wallet_ext_ref_type (one row per type); unique-violation
-- handling resolves deterministically by reading the existing settlement row, not by name.
CREATE UNIQUE INDEX uq_ledger_entries_wallet_ext_ref_settlement
    ON ledger_entries (wallet_id, external_reference_id)
    WHERE external_reference_id IS NOT NULL
      AND type IN ('PAYOUT', 'REFUND');
