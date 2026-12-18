package com.gnovoab.casino.wallet.service;

import com.gnovoab.casino.wallet.domain.LedgerEntry;
import com.gnovoab.casino.wallet.domain.TransactionType;
import com.gnovoab.casino.wallet.repository.LedgerEntryRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Reads the existing PAYOUT/REFUND settlement row in a fresh transaction after rollback. */
@Service
public class SettlementConflictResolver {

  private final LedgerEntryRepository ledgerEntryRepository;

  public SettlementConflictResolver(LedgerEntryRepository ledgerEntryRepository) {
    this.ledgerEntryRepository = ledgerEntryRepository;
  }

  @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
  public Optional<LedgerEntry> findSettlement(UUID walletId, String externalReferenceId) {
    return ledgerEntryRepository
        .findByWalletIdAndExternalReferenceIdAndTypeIn(
            walletId, externalReferenceId, List.of(TransactionType.PAYOUT, TransactionType.REFUND))
        .stream()
        .findFirst();
  }
}
