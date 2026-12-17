package com.gnovoab.casino.wallet.repository;

import com.gnovoab.casino.wallet.domain.LedgerEntry;
import com.gnovoab.casino.wallet.domain.TransactionType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LedgerEntryRepository
    extends JpaRepository<LedgerEntry, UUID>, JpaSpecificationExecutor<LedgerEntry> {

  /**
   * Finds a game ledger entry by wallet ID, external reference ID, and type. Used for permanent
   * deduplication (Tier 2) and PAYOUT prior-WAGER verification. Uses the partial unique index
   * {@code uq_ledger_entries_wallet_ext_ref_type}.
   */
  @Query(
      "SELECT le FROM LedgerEntry le WHERE le.walletId = :walletId AND le.externalReferenceId = :externalReferenceId AND le.type = :type")
  Optional<LedgerEntry> findByWalletIdAndExternalReferenceIdAndType(
      @Param("walletId") UUID walletId,
      @Param("externalReferenceId") String externalReferenceId,
      @Param("type") TransactionType type);

  /** Finds all settlement rows (PAYOUT/REFUND) for deterministic conflict re-resolution. */
  @Query(
      "SELECT le FROM LedgerEntry le WHERE le.walletId = :walletId AND le.externalReferenceId = :externalReferenceId AND le.type IN :types")
  List<LedgerEntry> findByWalletIdAndExternalReferenceIdAndTypeIn(
      @Param("walletId") UUID walletId,
      @Param("externalReferenceId") String externalReferenceId,
      @Param("types") Collection<TransactionType> types);
}
