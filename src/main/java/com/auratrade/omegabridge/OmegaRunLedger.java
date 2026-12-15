package com.auratrade.omegabridge;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The submitted runs. A run ID is readable through the API only if it is recorded here. */
@Repository
class OmegaRunLedger {

  record Run(
      UUID runId, String experiment, String requestSha256, Instant createdAt, Instant expiresAt) {}

  private final JdbcClient jdbc;

  OmegaRunLedger(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  void record(
      UUID runId,
      String experiment,
      String requestSha256,
      String submittedBy,
      Instant createdAt,
      Instant expiresAt) {
    jdbc.sql(
            """
            insert into omega_handoff_run (run_id, experiment, request_sha256, submitted_by,
                                           created_at, expires_at)
            values (:id, :experiment, :digest, :by, :created, :expires)
            """)
        .param("id", runId)
        .param("experiment", experiment)
        .param("digest", requestSha256)
        .param("by", submittedBy)
        .param("created", java.sql.Timestamp.from(createdAt))
        .param("expires", java.sql.Timestamp.from(expiresAt))
        .update();
  }

  Optional<Run> find(UUID runId) {
    return jdbc.sql(
            """
            select run_id, experiment, request_sha256, created_at, expires_at
            from omega_handoff_run where run_id = :id
            """)
        .param("id", runId)
        .query((rs, n) ->
            new Run(
                rs.getObject("run_id", UUID.class),
                rs.getString("experiment"),
                rs.getString("request_sha256"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("expires_at").toInstant()))
        .optional();
  }
}
