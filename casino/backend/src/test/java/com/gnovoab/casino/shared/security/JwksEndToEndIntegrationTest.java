package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.shared.web.RateLimitFilter;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@DisplayName("JWKS End-to-End Integration Tests (AC-WG-13, TM-M2, TM-L1)")
class JwksEndToEndIntegrationTest {

  private static final String CACHE_CONTROL = "public, max-age=300, stale-while-revalidate=60";

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private Clock clock;
  @Autowired private RateLimitFilter rateLimitFilter;

  private final ObjectMapper objectMapper = new ObjectMapper();

  @BeforeEach
  void setUp() {
    rateLimitFilter.reset();
  }

  @Test
  @DisplayName("Real /v1/auth/login RS256 token verifies against unauthenticated JWKS public key")
  void loginTokenVerifiesAgainstJwks() throws Exception {
    String accessToken = loginActivePlayer("jwks@endtoend.test", "jwks_e2e_user");

    MvcResult jwksResult =
        mockMvc
            .perform(get("/.well-known/jwks.json"))
            .andExpect(status().isOk())
            .andExpect(header().exists(HttpHeaders.ETAG))
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, CACHE_CONTROL))
            .andExpect(jsonPath("$.keys[0].kty").value("RSA"))
            .andExpect(jsonPath("$.keys[0].use").value("sig"))
            .andExpect(jsonPath("$.keys[0].alg").value("RS256"))
            .andExpect(jsonPath("$.keys[0].d").doesNotExist())
            .andReturn();

    String rawJwks = jwksResult.getResponse().getContentAsString();
    assertThat(rawJwks).doesNotContain("\"d\"").doesNotContain("\"p\"").doesNotContain("\"q\"");
    JsonNode jwk = objectMapper.readTree(rawJwks).get("keys").get(0);
    String kid = jwk.get("kid").asText();
    String etag =
        Objects.requireNonNull(jwksResult.getResponse().getHeader(HttpHeaders.ETAG), "ETag header");
    assertThat(etag).isEqualTo("\"" + kid + "\"");
    assertThat(kid).matches("^[A-Za-z0-9_-]{43}$");

    String[] parts = accessToken.split("\\.");
    JsonNode header = objectMapper.readTree(Base64.getUrlDecoder().decode(parts[0]));
    assertThat(header.get("kid").asText()).isEqualTo(kid);

    BigInteger modulus = new BigInteger(1, Base64.getUrlDecoder().decode(jwk.get("n").asText()));
    BigInteger exponent = new BigInteger(1, Base64.getUrlDecoder().decode(jwk.get("e").asText()));
    var publicKey =
        KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(modulus, exponent));
    Signature verifier = Signature.getInstance("SHA256withRSA");
    verifier.initVerify(publicKey);
    verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.UTF_8));
    assertThat(verifier.verify(Base64.getUrlDecoder().decode(parts[2]))).isTrue();

    mockMvc
        .perform(get("/.well-known/jwks.json").header(HttpHeaders.IF_NONE_MATCH, etag))
        .andExpect(status().isNotModified())
        .andExpect(header().string(HttpHeaders.ETAG, etag))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, CACHE_CONTROL));
  }

  @Test
  @DisplayName("Unauthenticated non-GET returns 401; authenticated non-GET returns 405")
  void nonGetMethodsFailClosed() throws Exception {
    for (String method : new String[] {"POST", "PUT", "PATCH", "DELETE"}) {
      mockMvc
          .perform(
              org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request(
                      org.springframework.http.HttpMethod.valueOf(method), "/.well-known/jwks.json")
                  .contentType(MediaType.APPLICATION_JSON))
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
    }

    String accessToken = loginActivePlayer("jwks405@endtoend.test", "jwks_405_user");
    mockMvc
        .perform(
            post("/.well-known/jwks.json")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                .contentType(MediaType.APPLICATION_JSON))
        .andExpect(status().isMethodNotAllowed())
        .andExpect(jsonPath("$.errorCode").value("METHOD_NOT_ALLOWED"));
  }

  @Test
  @DisplayName("121st GET /.well-known/jwks.json within one minute from same IP returns 429")
  void jwksRateLimitReturns429On121stRequest() throws Exception {
    for (int i = 1; i <= RateLimitFilter.JWKS_LIMIT_PER_MINUTE; i++) {
      mockMvc
          .perform(get("/.well-known/jwks.json"))
          .andExpect(status().isOk())
          .andExpect(header().string(RateLimitFilter.HEADER_LIMIT, "120"));
    }

    mockMvc
        .perform(get("/.well-known/jwks.json"))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
        .andExpect(header().exists(RateLimitFilter.HEADER_LIMIT))
        .andExpect(header().exists(RateLimitFilter.HEADER_REMAINING))
        .andExpect(header().exists(RateLimitFilter.HEADER_RESET))
        .andExpect(jsonPath("$.errorCode").value("RATE_LIMIT_EXCEEDED"));
  }

  private String loginActivePlayer(String email, String username) throws Exception {
    Player player =
        playerRepository.saveAndFlush(
            new Player(
                UUID.randomUUID(),
                "Jane",
                "Doe",
                LocalDate.of(1992, 5, 14),
                "10 Downing Street",
                "London",
                "SW1A 2AA",
                "GB",
                email,
                username,
                Objects.requireNonNull(passwordEncoder.encode("StrongPass123!")),
                PlayerStatus.ACTIVE,
                clock.instant()));
    assertThat(player.getId()).isNotNull();
    MvcResult login =
        mockMvc
            .perform(
                post("/v1/auth/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"identifier\":\"" + username + "\",\"password\":\"StrongPass123!\"}"))
            .andExpect(status().isOk())
            .andReturn();
    return objectMapper
        .readTree(login.getResponse().getContentAsString())
        .get("accessToken")
        .asText();
  }
}
