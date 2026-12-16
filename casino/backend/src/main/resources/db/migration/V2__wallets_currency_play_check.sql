-- Board #23 guardrail (coordinator decision): Phase 1 is single-currency play-money.
-- Enforce at the database (same technique as the pinned balance >= 0 CHECK) so no code
-- path can persist a non-PLAY wallet once mutations land.
ALTER TABLE wallets
    ADD CONSTRAINT wallets_currency_play_check CHECK (currency = 'PLAY');

-- specs/wallet.md §5: "Replaying a key after its 24h retention is treated as a new request" —
-- an expired-key deposit must append a SECOND ledger row under the same key. The V1
-- UNIQUE(wallet_id, idempotency_key) on ledger_entries contradicts that pin (and was proven
-- to reject the §5 flow in integration tests), so drop it here. Uniqueness within retention
-- is enforced by the idempotency marker checked under the players->wallets locks (ADR-002);
-- history queries use idx_ledger_entries_wallet_created.
ALTER TABLE ledger_entries
    DROP CONSTRAINT ledger_entries_wallet_id_idempotency_key_key;
