package com.gnovoab.casino.wallet.repository;

import com.gnovoab.casino.wallet.domain.LedgerEntry;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, UUID> {}
