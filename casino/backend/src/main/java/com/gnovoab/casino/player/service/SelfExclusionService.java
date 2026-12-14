package com.gnovoab.casino.player.service;

import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.domain.SelfExclusionRequest;
import com.gnovoab.casino.player.domain.SelfExclusionResponse;
import com.gnovoab.casino.player.service.SelfExclusionTransactionService.SelfExclusionActivation;
import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.IdentityHashService;
import com.gnovoab.casino.shared.web.CorrelationIdFilter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class SelfExclusionService {

  private static final Logger LOG = LoggerFactory.getLogger(SelfExclusionService.class);

  private final SelfExclusionTransactionService txService;
  private final IdentityHashService identityHashService;
  private final PasswordEncoder passwordEncoder;
  private final MeterRegistry meterRegistry;

  public SelfExclusionService(
      SelfExclusionTransactionService txService,
      IdentityHashService identityHashService,
      PasswordEncoder passwordEncoder,
      MeterRegistry meterRegistry) {
    this.txService = txService;
    this.identityHashService = identityHashService;
    this.passwordEncoder = passwordEncoder;
    this.meterRegistry = meterRegistry;
  }

  public SelfExclusionResponse selfExclude(UUID playerId, SelfExclusionRequest request) {
    Player player =
        txService.findPlayerById(playerId).orElseThrow(SelfExclusionService::unauthorized);
    if (player.getStatus() != PlayerStatus.ACTIVE) {
      count("already_excluded");
      throw selfExcluded();
    }
    if (!passwordEncoder.matches(request.currentPassword(), player.getPasswordHash())) {
      count("invalid_credentials");
      throw new CasinoException(
          HttpStatus.UNAUTHORIZED,
          "INVALID_CREDENTIALS",
          "Invalid Credentials",
          "The provided credentials are invalid.");
    }
    String identityHash =
        identityHashService.computeHash(
            player.getFirstName(),
            player.getLastName(),
            player.getDateOfBirth(),
            player.getPostcode());
    String mdcId = MDC.get(CorrelationIdFilter.MDC_KEY);
    String correlationId =
        (mdcId != null && !mdcId.isBlank()) ? mdcId : UUID.randomUUID().toString();
    SelfExclusionActivation activation =
        txService.activateSelfExclusion(playerId, identityHash, request.duration(), correlationId);
    if (activation instanceof SelfExclusionActivation.Activated activated) {
      count("success");
      LOG.info(
          "Player self-exclusion activated: playerId={}, duration={}",
          playerId,
          request.duration());
      return activated.response();
    }
    if (activation instanceof SelfExclusionActivation.AlreadyExcluded) {
      count("already_excluded");
      throw selfExcluded();
    }
    throw unauthorized();
  }

  private void count(String outcome) {
    meterRegistry.counter("player.self_exclusion.total", "outcome", outcome).increment();
  }

  private static CasinoException unauthorized() {
    return new CasinoException(
        HttpStatus.UNAUTHORIZED,
        "UNAUTHORIZED",
        "Unauthorized",
        "Missing, invalid, or expired authentication credentials.");
  }

  private static CasinoException selfExcluded() {
    return new CasinoException(
        HttpStatus.FORBIDDEN,
        "SELF_EXCLUDED",
        "Self-Excluded",
        "Account is blocked due to active self-exclusion.",
        null,
        true);
  }
}
