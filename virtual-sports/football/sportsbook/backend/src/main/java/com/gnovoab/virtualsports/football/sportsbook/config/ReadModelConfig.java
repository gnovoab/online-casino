package com.gnovoab.virtualsports.football.sportsbook.config;

import com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot.HttpSnapshotRecoveryClient;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot.SnapshotRecoveryPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/** Read-only Engine Snapshot recovery adapter (disabled by default; never used in Kafka poll). */
@Configuration
public class ReadModelConfig {

  @Bean
  public SnapshotRecoveryPort snapshotRecoveryPort(
      FeedProperties properties, JsonMapper jsonMapper) {
    return HttpSnapshotRecoveryClient.create(properties, jsonMapper);
  }
}
