package com.gnovoab.casino.shared.security;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.gnovoab.casino.shared.web.CorrelationIdFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.PathContainer;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * Guarantees one structured REFUND audit record per authenticated refund request (ADR-007 D9 /
 * TM-M3), including pre-service rejections short-circuited by validation (400), game authorization
 * (403), body cap (413), bulkhead (503), or rate limiting (429). Requests that reach the wallet
 * service mark the request attribute in {@code WalletTransactionService.finishInternal}; this
 * filter then emits nothing, avoiding duplicate records. Pre-service rejections never echo rejected
 * values, raw bodies, headers, tokens, or player PII: {@code gameId} and {@code refundReason} use
 * the bounded {@code "invalid"} sentinel and {@code externalReferenceId}/{@code transactionId} stay
 * null.
 *
 * <p>Not annotated with {@code @Component}; instantiated directly in {@code SecurityConfig}.
 */
public class InternalRefundAuditFilter extends OncePerRequestFilter {

  private static final Logger LOG = LoggerFactory.getLogger(InternalRefundAuditFilter.class);
  private static final ObjectMapper OBJECT_MAPPER = JsonMapper.builder().build();
  private static final PathPattern REFUNDS_PATTERN =
      PathPatternParser.defaultInstance.parse("/v1/internal/wallets/*/refunds");
  private static final String AUDIT_EMITTED_ATTRIBUTE =
      InternalRefundAuditFilter.class.getName() + ".auditEmitted";
  private static final String INVALID_SENTINEL = "invalid";

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    AuthenticatedService service = authenticatedService();
    if (service == null || !isRefundPost(request)) {
      filterChain.doFilter(request, response);
      return;
    }
    try {
      filterChain.doFilter(request, response);
    } finally {
      if (request.getAttribute(AUDIT_EMITTED_ATTRIBUTE) == null) {
        emitPreServiceAudit(service, response.getStatus());
      }
    }
  }

  /**
   * Marks the current HTTP request as having emitted its REFUND audit record from the service path
   * so the filter does not emit a second record. No-op outside a servlet request (unit tests).
   */
  public static void markAuditEmittedForCurrentRequest() {
    RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
    if (attributes instanceof ServletRequestAttributes servletAttributes) {
      servletAttributes.getRequest().setAttribute(AUDIT_EMITTED_ATTRIBUTE, Boolean.TRUE);
    }
  }

  private static @Nullable AuthenticatedService authenticatedService() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication != null
        && authentication.getPrincipal() instanceof AuthenticatedService service) {
      return service;
    }
    return null;
  }

  private static boolean isRefundPost(HttpServletRequest request) {
    if (!HttpMethod.POST.matches(request.getMethod())) {
      return false;
    }
    PathContainer path;
    try {
      path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication();
    } catch (IllegalArgumentException ex) {
      return false;
    }
    return REFUNDS_PATTERN.matches(path);
  }

  private static void emitPreServiceAudit(AuthenticatedService service, int status) {
    Map<String, @Nullable Object> audit = new LinkedHashMap<>();
    audit.put("serviceId", service.serviceId());
    audit.put("jti", service.jti());
    audit.put("gameId", INVALID_SENTINEL);
    audit.put("externalReferenceId", null);
    audit.put("transactionId", null);
    audit.put("transactionType", "REFUND");
    audit.put("refundReason", INVALID_SENTINEL);
    audit.put("outcome", outcomeForStatus(status));
    audit.put("replaySource", null);
    audit.put("settledWhileSelfExcluded", false);
    audit.put("correlationId", MDC.get(CorrelationIdFilter.MDC_KEY));
    audit.put("traceId", MDC.get("traceId"));
    audit.put("spanId", MDC.get("spanId"));
    try {
      String record = OBJECT_MAPPER.writeValueAsString(audit);
      if (status >= 500) {
        LOG.warn("{}", record);
      } else {
        LOG.info("{}", record);
      }
    } catch (JsonProcessingException ex) {
      LOG.warn("Refund audit record serialization failed");
    }
  }

  private static String outcomeForStatus(int status) {
    return switch (status) {
      case 400 -> "validation_error";
      case 403 -> "game_access_denied";
      case 413 -> "payload_too_large";
      case 429 -> "rate_limit_exceeded";
      case 503 -> "service_unavailable";
      default -> status >= 500 ? "error" : "rejected";
    };
  }
}
