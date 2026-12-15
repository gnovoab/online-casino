package com.gnovoab.casino.wallet.repository;

import com.gnovoab.casino.wallet.domain.IdempotencyRecord;
import org.springframework.data.jpa.repository.JpaRepository;

public interface IdempotencyRecordRepository
    extends JpaRepository<IdempotencyRecord, IdempotencyRecord.Id> {}
