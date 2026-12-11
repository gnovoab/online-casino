package com.gnovoab.casino.player.repository;

import com.gnovoab.casino.player.domain.ComplianceAuditLog;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ComplianceAuditLogRepository extends JpaRepository<ComplianceAuditLog, UUID> {}
