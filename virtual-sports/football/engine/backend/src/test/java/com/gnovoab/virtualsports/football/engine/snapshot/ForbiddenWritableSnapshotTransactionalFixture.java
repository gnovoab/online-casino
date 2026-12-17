package com.gnovoab.virtualsports.football.engine.snapshot;

import org.springframework.transaction.annotation.Transactional;

/** Test-only fixture proving the snapshot read-only transaction rule rejects writable methods. */
public class ForbiddenWritableSnapshotTransactionalFixture {

  @Transactional(readOnly = false)
  public void writeSomething() {
    // fixture only
  }
}
