package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.CasinoApplication;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

// Real SpringApplication runs: spring.config.import is resolved before @DynamicPropertySource would
// apply, and a real socket shows the loopback bind.
@Testcontainers
@DisplayName("local-wallet profile: real startup with script-generated keys (board #458)")
class LocalWalletProfileIntegrationTest {

  private static final String SLOT_PRIVATE = "slot-engine/SLOT_WALLET_SIGNING_PRIVATE_KEY_PEM";
  private static final String FOOTBALL_PRIVATE =
      "virtual-football/FOOTBALL_SERVICE_JWT_PRIVATE_KEY";

  @Container
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @TempDir private static @Nullable Path tempDir;

  private static Path keys() {
    return Objects.requireNonNull(tempDir);
  }

  @BeforeAll
  static void generateKeys() throws Exception {
    Process process =
        new ProcessBuilder("bash", "../scripts/local-wallet-keys.sh", keys().toString())
            .inheritIO()
            .start();
    assertThat(process.waitFor()).isZero();
  }

  // Spring Data's static JpaMetamodel cache keeps every closed JPA context reachable (about 8 MB
  // each), which exhausts the shared test JVM. It only memoizes, so clearing it is safe.
  @AfterEach
  void releaseClosedContexts() throws ClassNotFoundException {
    ReflectionTestUtils.invokeMethod(
        Class.forName("org.springframework.data.jpa.util.JpaMetamodel"), "clear");
  }

  private static ConfigurableApplicationContext start(String profiles, String... overrides) {
    List<String> args =
        new ArrayList<>(
            List.of(
                "--server.port=0",
                // Keeps closed contexts collectable: the global registry outlives the application.
                "--management.metrics.use-global-registry=false",
                "--DB_URL=" + POSTGRES.getJdbcUrl(),
                "--DB_USER=" + POSTGRES.getUsername(),
                "--DB_PASSWORD=" + POSTGRES.getPassword(),
                "--CASINO_PREVIEW_ENABLED=true",
                "--casino.security.identity-hash.pepper=test-local-wallet-pepper",
                "--CASINO_LOCAL_WALLET_PUBLIC_KEY_DIR=" + keys().resolve("casino"),
                "--CASINO_LOCAL_WALLET_SLOT_ENGINE_ENABLED=true",
                "--CASINO_LOCAL_WALLET_VIRTUAL_FOOTBALL_ENABLED=true"));
    // A later duplicate of an option would be joined with commas, so overrides replace.
    for (String override : overrides) {
      String name = override.substring(0, override.indexOf('=') + 1);
      args.removeIf(arg -> arg.startsWith(name));
      args.add(override);
    }
    return new SpringApplicationBuilder(CasinoApplication.class)
        .profiles(profiles.split(","))
        .run(args.toArray(String[]::new));
  }

  private static String token(String service, String privateKeyFile) throws Exception {
    String pem = Files.readString(keys().resolve(privateKeyFile), StandardCharsets.US_ASCII);
    byte[] der = Base64.getMimeDecoder().decode(pem.replaceAll("-----[A-Z ]+-----", ""));
    PrivateKey key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
    long now = Instant.now().getEpochSecond();
    return ServiceJwtTestSupport.signRaw(
        "{\"alg\":\"RS256\",\"typ\":\"service+jwt\",\"kid\":\"%s-2026-01\"}".formatted(service),
        "{\"iss\":\"%s\",\"sub\":\"%s\",\"aud\":\"casino-wallet-internal\",\"iat\":%d,\"exp\":%d,\"jti\":\"%s\"}"
            .formatted(service, service, now, now + 60, UUID.randomUUID()),
        key);
  }

  private static HttpResponse<String> send(
      ConfigurableApplicationContext context, String method, String operation, String token)
      throws IOException, InterruptedException {
    String port = context.getEnvironment().getRequiredProperty("local.server.port");
    URI uri =
        URI.create(
            "http://127.0.0.1:%s/v1/internal/wallets/%s/%s"
                .formatted(port, UUID.randomUUID(), operation));
    HttpRequest.Builder request =
        HttpRequest.newBuilder(uri)
            .header("Content-Type", "application/json")
            .method(method, HttpRequest.BodyPublishers.ofString("POST".equals(method) ? "{}" : ""));
    if (!token.isEmpty()) {
      request.header("Authorization", "Bearer " + token);
    }
    try (HttpClient client = HttpClient.newHttpClient()) {
      return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
  }

  private static final String LOOKUP =
      "ledger-entries?externalReferenceId=round-001&type=WAGER&gameId=";

  @Test
  @DisplayName("Configured clients are authenticated; operations, keys and games stay restricted")
  void enablesConfiguredClientsOnly() throws Exception {
    try (ConfigurableApplicationContext context = start("preview,local-wallet")) {
      String slot = token("slot-engine", SLOT_PRIVATE);
      String football = token("virtual-football", FOOTBALL_PRIVATE);

      assertThat(send(context, "GET", LOOKUP + "classic-3reel", slot).body())
          .contains("PLAYER_NOT_FOUND");
      assertThat(send(context, "GET", LOOKUP + "virtual-football", football).body())
          .contains("PLAYER_NOT_FOUND");
      assertThat(send(context, "GET", LOOKUP + "virtual-football", slot).body())
          .contains("GAME_ACCESS_DENIED");
      assertThat(send(context, "POST", "refunds", slot).statusCode()).isEqualTo(403);
      assertThat(send(context, "POST", "refunds", football).statusCode()).isEqualTo(400);
      assertThat(send(context, "GET", LOOKUP + "classic-3reel", "").statusCode()).isEqualTo(401);
      assertThat(
              send(context, "GET", LOOKUP + "classic-3reel", token("slot-engine", FOOTBALL_PRIVATE))
                  .statusCode())
          .isEqualTo(401);
    }
  }

  @Test
  @DisplayName("A client that is not opted in stays unavailable")
  void clientNotOptedInIsUnavailable() throws Exception {
    try (ConfigurableApplicationContext context =
        start("preview,local-wallet", "--CASINO_LOCAL_WALLET_SLOT_ENGINE_ENABLED=false")) {
      String slot = token("slot-engine", SLOT_PRIVATE);
      assertThat(send(context, "GET", LOOKUP + "classic-3reel", slot).statusCode()).isEqualTo(503);
    }
  }

  @Test
  @DisplayName("Opting in slot-engine alone, as the local stack does, leaves virtual-football off")
  void slotEngineOnlyOptIn() throws Exception {
    try (ConfigurableApplicationContext context =
        start("preview,local-wallet", "--CASINO_LOCAL_WALLET_VIRTUAL_FOOTBALL_ENABLED=false")) {
      String slot = token("slot-engine", SLOT_PRIVATE);
      String football = token("virtual-football", FOOTBALL_PRIVATE);
      assertThat(send(context, "GET", LOOKUP + "classic-3reel", slot).body())
          .contains("PLAYER_NOT_FOUND");
      assertThat(send(context, "GET", LOOKUP + "virtual-football", football).statusCode())
          .isEqualTo(503);
    }
  }

  @Test
  @DisplayName("preview alone still denies the internal API, even with local-wallet settings set")
  void previewAloneIsUnchanged() throws Exception {
    try (ConfigurableApplicationContext context = start("preview")) {
      assertThat(context.getBean(InternalSecurityProperties.class).enabled()).isFalse();
      String slot = token("slot-engine", SLOT_PRIVATE);
      assertThat(send(context, "GET", LOOKUP + "classic-3reel", slot).statusCode()).isEqualTo(403);
    }
  }

  @ParameterizedTest(name = "{0} {1}")
  @CsvSource(
      delimiter = '|',
      value = {
        "preview,local-wallet | --server.address=0.0.0.0 | loopback server.address",
        "preview,local-wallet | --CASINO_ALLOWED_ORIGIN=https://casino.example.com | loopback CORS",
        "local-wallet,preview | --server.port=0 | order preview first",
        "preview,local-wallet,dev | --server.port=0 | exactly the profiles",
        "preview,local-wallet,uat | --server.port=0 | uat profile rejected",
        "preview,local-wallet | --CASINO_PREVIEW_ENABLED=false | CASINO_PREVIEW_ENABLED",
        "preview,local-wallet | --LOCAL_WALLET_SLOT_ENGINE_PUBLIC_KEY_PEM= | keys must hold",
        "preview,local-wallet | --CASINO_LOCAL_WALLET_PUBLIC_KEY_DIR=/nonexistent-keys | nonexistent-keys",
      })
  @DisplayName("Non-loopback or incomplete configurations abort startup")
  void abortsStartup(String profiles, String override, String message) {
    assertAborts(message, profiles, override);
  }

  @Test
  @DisplayName("A non-loopback database host is refused, even as a failover entry")
  void abortsOnNonLoopbackDatabaseHost() {
    // The first host is the real container, so startup reaches the guard.
    String url =
        "--DB_URL=jdbc:postgresql://%s:%d,db.example.invalid:5432/%s"
            .formatted(
                POSTGRES.getHost(), POSTGRES.getFirstMappedPort(), POSTGRES.getDatabaseName());
    assertAborts("loopback PostgreSQL", "preview,local-wallet", url);
  }

  @Test
  @DisplayName("local-wallet without preview cannot be served on a non-loopback address")
  void abortsWithoutPreview() {
    assertAborts(
        "exactly the profiles",
        "local-wallet",
        "--server.address=0.0.0.0",
        "--CASINO_ALLOWED_ORIGIN=https://casino.example.com",
        "--casino.security.jwt.allow-ephemeral-keys=true");
  }

  private static void assertAborts(String message, String profiles, String... overrides) {
    assertThatThrownBy(() -> start(profiles, overrides).close())
        .satisfies(
            failure -> assertThat(Arrays.toString(causes(failure).toArray())).contains(message));
  }

  private static List<String> causes(Throwable failure) {
    List<String> messages = new ArrayList<>();
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      messages.add(String.valueOf(cause.getMessage()));
    }
    return messages;
  }
}
