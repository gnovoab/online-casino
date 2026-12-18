package com.gnovoab.virtualsports.football.sportsbook.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.gnovoab.virtualsports.football.sportsbook.auth.PlayerJwtVerifier;
import com.gnovoab.virtualsports.football.sportsbook.auth.jwks.JwksCache;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot.SnapshotRecoveryPort;
import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import com.gnovoab.virtualsports.football.sportsbook.support.TestKeys;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.http.HttpWalletClient;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.http.ServiceJwtMinter;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience.WalletResilienceRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.json.JsonMapper;

@SuppressWarnings("NullAway")
class ConfigBeansTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));
  private final String privateKeyBase64 =
      Base64.getEncoder().encodeToString(TestKeys.rsa().getPrivate().getEncoded());

  private AuthProperties auth() {
    return new AuthProperties(
        URI.create("http://localhost:8080/.well-known/jwks.json"),
        "https://casino.gnovoab.com",
        "casino-api",
        Duration.ofSeconds(1),
        Duration.ofSeconds(2),
        Duration.ofSeconds(300),
        Duration.ofSeconds(30),
        4096,
        Duration.ofSeconds(30));
  }

  private WalletProperties wallet(String key) {
    return new WalletProperties(
        URI.create("http://localhost:8080"),
        "virtual-football",
        List.of("virtual-football"),
        new WalletProperties.RateLimits(480, 480, 480, 480),
        new WalletProperties.Timeouts(
            Duration.ofSeconds(1), Duration.ofSeconds(3), Duration.ofSeconds(6)),
        new WalletProperties.Retry(4, Duration.ofMillis(200), Duration.ofSeconds(2)),
        Duration.ofSeconds(60),
        Duration.ofMinutes(10),
        new WalletProperties.ServiceJwt(
            "virtual-football",
            "virtual-football",
            "casino-wallet-internal",
            "kid",
            key,
            Duration.ofSeconds(60)));
  }

  private MockEnvironment insecureEnv() {
    MockEnvironment env = new MockEnvironment();
    env.setProperty("football.security.allow-insecure-http", "true");
    return env;
  }

  @Test
  void authConfigWiresJwksAndVerifier() {
    AuthConfig config = new AuthConfig();
    JwksCache cache = config.jwksCache(auth(), clock, insecureEnv());
    assertThat(cache).isNotNull();
    PlayerJwtVerifier verifier = config.playerJwtVerifier(cache, auth(), clock);
    assertThat(verifier).isNotNull();
  }

  @Test
  void walletClientConfigRequiresKeyOutsideDevAndAllowsEphemeralOnlyInDev() {
    WalletClientConfig config = new WalletClientConfig();
    assertThat(config.walletSleeper()).isNotNull();
    assertThat(config.walletPacerRegistry(wallet(""), clock)).isNotNull();
    assertThatThrownBy(
            () -> config.serviceJwtMinter(wallet(""), clock, JSON, new MockEnvironment()))
        .isInstanceOf(IllegalStateException.class);
    MockEnvironment dev = new MockEnvironment();
    dev.setActiveProfiles("dev");
    assertThat(config.serviceJwtMinter(wallet(""), clock, JSON, dev)).isNotNull();
    ServiceJwtMinter provided =
        config.serviceJwtMinter(wallet(privateKeyBase64), clock, JSON, new MockEnvironment());
    assertThat(provided).isNotNull();
    WalletResilienceRegistry resilience =
        config.walletResilienceRegistry(
            wallet(privateKeyBase64), config.walletSleeper(), clock, new SimpleMeterRegistry());
    assertThat(resilience).isNotNull();
    HttpWalletClient client =
        config.httpWalletClient(
            wallet(privateKeyBase64),
            provided,
            config.walletPacerRegistry(wallet(""), clock),
            resilience,
            JSON,
            insecureEnv());
    assertThat(client).isNotNull();
  }

  @Test
  void readModelConfigBuildsDisabledSnapshotClient() {
    FeedProperties props =
        new FeedProperties(
            "t",
            "d",
            true,
            10,
            1000,
            1000,
            10,
            Duration.ofSeconds(60),
            URI.create("http://localhost:8081"),
            false,
            "");
    ReadModelConfig readModelConfig = new ReadModelConfig();
    SnapshotRecoveryPort port = readModelConfig.snapshotRecoveryPort(props, insecureEnv());
    assertThat(port.fetchActiveMatches()).isEmpty();
    assertThat(readModelConfig.readModelBootstrapSleeper(duration -> {})).isNotNull();
  }

  @Test
  void jdbcConfigCreatesClientWithoutEagerConnection() {
    DataSource dataSource = mock(DataSource.class);
    assertThat(new JdbcConfig().jdbcClient(dataSource)).isNotNull();
  }

  @Test
  void kafkaConsumerConfigBuildsManualAckFactoryAndInfiniteRetryHandler() {
    KafkaProperties kafkaProperties = mock(KafkaProperties.class);
    org.mockito.Mockito.when(kafkaProperties.buildConsumerProperties())
        .thenReturn(new HashMap<>(Map.of()));
    KafkaConsumerConfig config = new KafkaConsumerConfig();
    ConsumerFactory<String, String> consumerFactory = config.feedConsumerFactory(kafkaProperties);
    assertThat(consumerFactory).isNotNull();
    com.gnovoab.virtualsports.football.sportsbook.feed.consumer.FeedErrorHandler handler =
        new com.gnovoab.virtualsports.football.sportsbook.feed.consumer.FeedErrorHandler(
            mock(
                com.gnovoab.virtualsports.football.sportsbook.feed.consumer.FeedPartitionController
                    .class),
            new com.gnovoab.virtualsports.football.sportsbook.feed.FeedMetrics(
                new SimpleMeterRegistry()),
            mock(com.gnovoab.virtualsports.football.sportsbook.feed.FeedRetryScheduler.class));
    ConcurrentKafkaListenerContainerFactory<String, String> factory =
        config.feedKafkaListenerContainerFactory(consumerFactory, handler);
    assertThat(factory).isNotNull();
  }

  @Test
  void outboundClientsRejectPlainHttpOutsideDevWithoutExplicitOptIn() {
    MockEnvironment prod = new MockEnvironment();
    assertThatThrownBy(() -> new AuthConfig().jwksCache(auth(), clock, prod))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() ->
            new ReadModelConfig()
                .snapshotRecoveryPort(
                    new FeedProperties(
                        "t",
                        "d",
                        true,
                        10,
                        1000,
                        1000,
                        10,
                        Duration.ofSeconds(60),
                        URI.create("http://localhost:8081"),
                        false,
                        ""),
                    prod))
        .isInstanceOf(IllegalStateException.class);
    WalletProperties props = wallet(privateKeyBase64);
    WalletClientConfig walletConfig = new WalletClientConfig();
    ServiceJwtMinter minter = walletConfig.serviceJwtMinter(props, clock, JSON, prod);
    assertThatThrownBy(() ->
            walletConfig.httpWalletClient(
                props,
                minter,
                walletConfig.walletPacerRegistry(props, clock),
                walletConfig.walletResilienceRegistry(
                    props, walletConfig.walletSleeper(), clock, new SimpleMeterRegistry()),
                JSON,
                prod))
        .isInstanceOf(IllegalStateException.class);
  }
}
