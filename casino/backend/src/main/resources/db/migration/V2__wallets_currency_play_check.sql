-- Board #23 guardrail (coordinator decision): Phase 1 is single-currency play-money.
-- Enforce at the database (same technique as the pinned balance >= 0 CHECK) so no code
-- path can persist a non-PLAY wallet once mutations land.
ALTER TABLE wallets
    ADD CONSTRAINT wallets_currency_play_check CHECK (currency = 'PLAY');
