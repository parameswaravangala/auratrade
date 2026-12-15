package com.auratrade.omegabridge;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The submitted runs. A run ID is readable through the API only if it is recorded here. The state
 * column is owned by the host; capacity is counted from it, never from the inbox files.
 */
@Repository
class OmegaRunLedger {

  static final String SUBMITTING = "SUBMITTING";
  static final String PENDING = "PENDING";
  static final String TERMINAL = "TERMINAL";
  static final String FAILED = "FAILED";
  static final String CLOSED = "CLOSED";

  record Run(
      UUID runId,
      String experiment,
      String requestSha256,
      String state,
      Instant createdAt,
      Instant expiresAt) {}

  private final JdbcClient jdbc;

  OmegaRunLedger(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Serialises capacity checks across submitters. Must run inside a transaction: the lock is held
   * until that transaction commits or rolls back.
   */
  void lockCapacity() {
    jdbc.sql(
            "select count(*) from (select pg_advisory_xact_lock(hashtext('omega_handoff_capacity'))) t")
        .query(Long.class)
        .single();
  }

  /** Runs that hold capacity right now: reserved or published, and before their deadline. */
  long activeCount(Instant now) {
    return jdbc.sql(
            """
            select count(*) from omega_handoff_run
            where state in ('SUBMITTING', 'PENDING') and expires_at > :now
            """)
        .param("now", Timestamp.from(now))
        .query(Long.class)
        .single();
  }

  void insert(
      UUID runId,
      String experiment,
      String requestSha256,
      String submittedBy,
      String state,
      Instant createdAt,
      Instant expiresAt) {
    jdbc.sql(
            """
            insert into omega_handoff_run (run_id, experiment, request_sha256, submitted_by,
                                           state, created_at, expires_at)
            values (:id, :experiment, :digest, :by, :state, :created, :expires)
            """)
        .param("id", runId)
        .param("experiment", experiment)
        .param("digest", requestSha256)
        .param("by", submittedBy)
        .param("state", state)
        .param("created", Timestamp.from(createdAt))
        .param("expires", Timestamp.from(expiresAt))
        .update();
  }

  void setState(UUID runId, String state) {
    jdbc.sql("update omega_handoff_run set state = :state where run_id = :id")
        .param("state", state)
        .param("id", runId)
        .update();
  }

  /** Closes a run that is still open. A run already FAILED or CLOSED is left as it is. */
  void closeOpen(UUID runId) {
    jdbc.sql(
            """
            update omega_handoff_run set state = 'TERMINAL'
            where run_id = :id and state in ('SUBMITTING', 'PENDING')
            """)
        .param("id", runId)
        .update();
  }

  /** Reserved runs older than the grace period whose publish never finished. */
  List<Run> submittingBefore(Instant cutoff, int limit) {
    return jdbc.sql(
            """
            select run_id, experiment, request_sha256, state, created_at, expires_at
            from omega_handoff_run
            where state = 'SUBMITTING' and created_at < :cutoff
            order by created_at limit :limit
            """)
        .param("cutoff", Timestamp.from(cutoff))
        .param("limit", limit)
        .query(this::mapRun)
        .list();
  }

  /** Runs past retention whose request file should be removed. */
  List<Run> closableBefore(Instant cutoff, int limit) {
    return jdbc.sql(
            """
            select run_id, experiment, request_sha256, state, created_at, expires_at
            from omega_handoff_run
            where state in ('PENDING', 'TERMINAL', 'FAILED') and expires_at < :cutoff
            order by expires_at limit :limit
            """)
        .param("cutoff", Timestamp.from(cutoff))
        .param("limit", limit)
        .query(this::mapRun)
        .list();
  }

  Optional<Run> find(UUID runId) {
    return jdbc.sql(
            """
            select run_id, experiment, request_sha256, state, created_at, expires_at
            from omega_handoff_run where run_id = :id
            """)
        .param("id", runId)
        .query(this::mapRun)
        .optional();
  }

  private Run mapRun(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
    return new Run(
        rs.getObject("run_id", UUID.class),
        rs.getString("experiment"),
        rs.getString("request_sha256"),
        rs.getString("state"),
        rs.getTimestamp("created_at").toInstant(),
        rs.getTimestamp("expires_at").toInstant());
  }
}
