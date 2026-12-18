package com.gnovoab.virtualsports.football.sportsbook.walletclient;

import com.gnovoab.virtualsports.football.sportsbook.shared.TraceHeaderValidator;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Validated causal trace/correlation context propagated on outbound wallet calls. */
public record WalletCallContext(
    @Nullable String correlationId, @Nullable String traceParent, @Nullable String traceState) {

  public static WalletCallContext empty() {
    return new WalletCallContext(null, null, null);
  }

  /**
   * Keeps valid incoming trace/correlation fields and generates a valid recovery context otherwise.
   */
  public WalletCallContext sanitizedOrRecovery() {
    String validTrace = TraceHeaderValidator.validTraceParent(traceParent);
    if (validTrace == null) {
      String traceId = UUID.randomUUID().toString().replace("-", "");
      String spanId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
      validTrace = "00-" + traceId + "-" + spanId + "-01";
    }
    String validState = TraceHeaderValidator.validTraceState(traceState);
    String validCorrelation = TraceHeaderValidator.validCorrelationId(correlationId);
    if (validCorrelation == null) {
      validCorrelation = UUID.randomUUID().toString();
    }
    return new WalletCallContext(validCorrelation, validTrace, validState);
  }
}
