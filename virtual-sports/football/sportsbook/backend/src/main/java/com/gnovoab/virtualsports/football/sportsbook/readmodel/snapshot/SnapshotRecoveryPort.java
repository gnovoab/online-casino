package com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot;

import java.util.List;
import java.util.Optional;

/**
 * Read-only Engine Snapshot API recovery port used for bootstrap/gap recovery OUTSIDE the Kafka
 * poll/apply transaction path.
 */
public interface SnapshotRecoveryPort {

  List<MatchSnapshot> fetchActiveMatches();

  Optional<MatchSnapshot> fetchSnapshot(String seriesId);
}
