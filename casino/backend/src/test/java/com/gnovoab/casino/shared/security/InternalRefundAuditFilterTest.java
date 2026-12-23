package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gnovoab.casino.shared.web.CorrelationIdFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletResponse;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@DisplayName("InternalRefundAuditFilter Tests (ADR-007 D9, TM-M3)")
class InternalRefundAuditFilterTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String SERVICE_ID = "slot-engine";
  private static final UUID JTI = UUID.fromString("11111111-2222-3333-4444-555555555555");

  private final InternalRefundAuditFilter filter = new InternalRefundAuditFilter();
  private Logger logger;
  private ListAppender<ILoggingEvent> appender;

  @BeforeEach
  void setUp() {
    logger = (Logger) LoggerFactory.getLogger(InternalRefundAuditFilter.class);
    appender = new ListAppender<>();
    appender.setContext(logger.getLoggerContext());
    appender.start();
    logger.addAppender(appender);
    setPrincipal(SERVICE_ID);
  }

  @AfterEach
  void tearDown() {
    logger.detachAppender(appender);
    appender.stop();
    SecurityContextHolder.clearContext();
    RequestContextHolder.resetRequestAttributes();
    MDC.clear();
  }

  @Test
  @DisplayName("Authenticated pre-service 400 emits one allowlisted audit with invalid sentinels")
  void preServiceRejectionEmitsSanitizedAudit() throws Exception {
    String correlationId = UUID.randomUUID().toString();
    MDC.put(CorrelationIdFilter.MDC_KEY, correlationId);
    MDC.put("traceId", "0123456789abcdef0123456789abcdef");
    MDC.put("spanId", "0123456789abcdef");
    MockHttpServletRequest request =
        new MockHttpServletRequest(
            "POST", "/v1/internal/wallets/" + UUID.randomUUID() + "/refunds");
    request.addHeader("Authorization", "Bearer secret.jwt.token");
    request.addHeader("Idempotency-Key", "bad key with space");
    MockHttpServletResponse response = new MockHttpServletResponse();

    filter.doFilter(request, response, statusChain(400));

    List<JsonNode> audits = auditEvents();
    assertThat(audits).hasSize(1);
    JsonNode audit = audits.getFirst();
    List<String> fields = new ArrayList<>();
    audit.fieldNames().forEachRemaining(fields::add);
    assertThat(fields)
        .containsExactlyInAnyOrder(
            "serviceId",
            "jti",
            "gameId",
            "externalReferenceId",
            "transactionId",
            "transactionType",
            "refundReason",
            "outcome",
            "replaySource",
            "settledWhileSelfExcluded",
            "correlationId",
            "traceId",
            "spanId");
    assertThat(audit.get("serviceId").asText()).isEqualTo(SERVICE_ID);
    assertThat(audit.get("jti").asText()).isEqualTo(JTI.toString());
    assertThat(audit.get("gameId").asText()).isEqualTo("invalid");
    assertThat(audit.get("externalReferenceId").isNull()).isTrue();
    assertThat(audit.get("transactionId").isNull()).isTrue();
    assertThat(audit.get("transactionType").asText()).isEqualTo("REFUND");
    assertThat(audit.get("refundReason").asText()).isEqualTo("invalid");
    assertThat(audit.get("outcome").asText()).isEqualTo("validation_error");
    assertThat(audit.get("replaySource").isNull()).isTrue();
    assertThat(audit.get("settledWhileSelfExcluded").asBoolean()).isFalse();
    assertThat(audit.get("correlationId").asText()).isEqualTo(correlationId);
    assertThat(audit.get("traceId").asText()).isEqualTo("0123456789abcdef0123456789abcdef");
    assertThat(audit.get("spanId").asText()).isEqualTo("0123456789abcdef");
    assertThat(audit.toString())
        .doesNotContain("playerId")
        .doesNotContain("secret.jwt.token")
        .doesNotContain("Bearer")
        .doesNotContain("bad key with space");
  }

  @Test
  @DisplayName("Status bounds map to fixed outcome values and 5xx logs at WARN")
  void outcomeMappingIsBounded() throws Exception {
    Map<Integer, String> expected =
        Map.of(
            400, "validation_error",
            403, "game_access_denied",
            413, "payload_too_large",
            418, "rejected",
            429, "rate_limit_exceeded",
            500, "error",
            503, "service_unavailable");
    for (Map.Entry<Integer, String> entry : expected.entrySet()) {
      appender.list.clear();
      MockHttpServletRequest request =
          new MockHttpServletRequest(
              "POST", "/v1/internal/wallets/" + UUID.randomUUID() + "/refunds");
      MockHttpServletResponse response = new MockHttpServletResponse();

      filter.doFilter(request, response, statusChain(entry.getKey()));

      List<JsonNode> audits = auditEvents();
      assertThat(audits).hasSize(1);
      assertThat(audits.getFirst().get("outcome").asText()).isEqualTo(entry.getValue());
      assertThat(audits.getFirst().get("refundReason").asText()).isEqualTo("invalid");
      assertThat(audits.getFirst().get("gameId").asText()).isEqualTo("invalid");
      if (entry.getKey() >= 500) {
        assertThat(appender.list)
            .filteredOn(event -> event.getFormattedMessage().startsWith("{"))
            .allSatisfy(event -> assertThat(event.getLevel()).isEqualTo(Level.WARN));
      } else {
        assertThat(appender.list)
            .filteredOn(event -> event.getFormattedMessage().startsWith("{"))
            .allSatisfy(event -> assertThat(event.getLevel()).isEqualTo(Level.INFO));
      }
    }
  }

  @Test
  @DisplayName("Service-marked refund request emits no duplicate filter audit")
  void serviceMarkedRequestIsNotDoubleAudited() throws Exception {
    MockHttpServletRequest request =
        new MockHttpServletRequest(
            "POST", "/v1/internal/wallets/" + UUID.randomUUID() + "/refunds");
    MockHttpServletResponse response = new MockHttpServletResponse();
    RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

    filter.doFilter(
        request,
        response,
        (req, res) -> {
          ((HttpServletResponse) res).setStatus(200);
          InternalRefundAuditFilter.markAuditEmittedForCurrentRequest();
        });

    assertThat(auditEvents()).isEmpty();
  }

  @Test
  @DisplayName("Non-POST, non-refund, and unauthenticated requests pass through without audit")
  void nonRefundOrUnauthenticatedRequestsAreIgnored() throws Exception {
    String playerId = UUID.randomUUID().toString();
    List<MockHttpServletRequest> ignored = new ArrayList<>();
    ignored.add(new MockHttpServletRequest("GET", "/v1/internal/wallets/" + playerId + "/refunds"));
    ignored.add(new MockHttpServletRequest("POST", "/v1/internal/wallets/" + playerId + "/wagers"));
    MockHttpServletRequest malformed =
        new MockHttpServletRequest("POST", "/v1/internal/wallets/" + playerId + "/refunds") {
          @Override
          public String getRequestURI() {
            throw new IllegalArgumentException("bad path");
          }
        };
    ignored.add(malformed);
    for (MockHttpServletRequest request : ignored) {
      MockHttpServletResponse response = new MockHttpServletResponse();
      FilterChain chain = mock(FilterChain.class);
      filter.doFilter(request, response, chain);
      verify(chain).doFilter(request, response);
    }
    SecurityContextHolder.clearContext();
    MockHttpServletRequest unauth =
        new MockHttpServletRequest("POST", "/v1/internal/wallets/" + playerId + "/refunds");
    MockHttpServletResponse unauthResponse = new MockHttpServletResponse();
    FilterChain unauthChain = mock(FilterChain.class);
    filter.doFilter(unauth, unauthResponse, unauthChain);
    verify(unauthChain).doFilter(unauth, unauthResponse);
    assertThat(auditEvents()).isEmpty();
  }

  @Test
  @DisplayName("Non-service principal passes through without audit")
  void nonServicePrincipalIsIgnored() throws Exception {
    SecurityContextHolder.getContext()
        .setAuthentication(
            new UsernamePasswordAuthenticationToken(
                "player", null, List.of(new SimpleGrantedAuthority("ROLE_PLAYER"))));
    MockHttpServletRequest request =
        new MockHttpServletRequest(
            "POST", "/v1/internal/wallets/" + UUID.randomUUID() + "/refunds");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    verify(chain).doFilter(request, response);
    assertThat(auditEvents()).isEmpty();
  }

  @Test
  @DisplayName("Mark helper is a safe no-op outside a servlet request")
  void markHelperNoOpOutsideRequest() {
    RequestContextHolder.resetRequestAttributes();
    InternalRefundAuditFilter.markAuditEmittedForCurrentRequest();
    assertThat(RequestContextHolder.getRequestAttributes()).isNull();
  }

  @Test
  @DisplayName("Filter still delegates on authenticated refund and never swallows chain exception")
  void chainExceptionPropagatesAndStillAudits() throws Exception {
    MockHttpServletRequest request =
        new MockHttpServletRequest(
            "POST", "/v1/internal/wallets/" + UUID.randomUUID() + "/refunds");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain =
        (req, res) -> {
          throw new jakarta.servlet.ServletException("boom");
        };

    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> filter.doFilter(request, response, chain))
        .isInstanceOf(jakarta.servlet.ServletException.class);
    assertThat(auditEvents()).hasSize(1);
  }

  private static FilterChain statusChain(int status) {
    return (req, res) -> ((HttpServletResponse) res).setStatus(status);
  }

  private List<JsonNode> auditEvents() throws Exception {
    List<JsonNode> audits = new ArrayList<>();
    for (ILoggingEvent event : appender.list) {
      String message = event.getFormattedMessage();
      if (message.startsWith("{")) {
        audits.add(MAPPER.readTree(message));
      }
    }
    return audits;
  }

  private static void setPrincipal(String serviceId) {
    AuthenticatedService principal =
        new AuthenticatedService(
            serviceId,
            JTI.toString(),
            Set.of("virtual-football"),
            new BigDecimal("10000.00"),
            new BigDecimal("1000000.00"),
            null);
    SecurityContextHolder.getContext()
        .setAuthentication(
            new UsernamePasswordAuthenticationToken(
                principal, null, List.of(new SimpleGrantedAuthority("ROLE_GAME_SERVICE"))));
  }
}
