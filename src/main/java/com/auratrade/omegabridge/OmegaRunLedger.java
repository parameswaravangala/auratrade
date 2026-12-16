package com.auratrade.omegabridge;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The submitted runs. A run ID is readable through the API only if it is recorded here. The state
 * and outcome columns are owned by the host. Every state change is a conditional update (compare
 * and set on the current state), so a late writer cannot overwrite a decision.
 */
@Repository
class OmegaRunLedger {

  static final String SUBMITTING = "SUBMITTING";
  static final String PENDING = "PENDING";
  static final String TERMINAL = "TERMINAL";
  static final String FAILED = "FAILED";
  static final String CLOSED = "CLOSED";

  /**
   * A decided outcome, written once. {@code verified} is true only for a signed runner result, in
   * which case {@code envelopeSha256} and {@code signedAt} identify the envelope that decided it.
   */
  record Outcome(
      String state,
      String reason,
      String n,
      String engine,
      boolean verified,
      String envelopeSha256,
      Instant signedAt,
      Instant decidedAt) {}

  record Run(
      UUID runId,
      String experiment,
      String requestSha256,
      String submittedBy,
      int maxN,
      String state,
      Instant createdAt,
      Instant expiresAt,
      Optional<Outcome> outcome) {}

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

  /**
   * Serialises publishing and reaping of one run. Must run inside a transaction; the lock is held
   * until it commits or rolls back. Publish and reap both take it before they read the state, so a
   * delayed publisher and the reaper cannot interleave.
   */
  void lockRun(UUID runId) {
    jdbc.sql("select count(*) from (select pg_advisory_xact_lock(hashtext(:key))) t")
        .param("key", "omega_run:" + runId)
        .query(Long.class)
        .single();
  }

  /**
   * Runs that hold capacity: reserved or published, and not yet decided. A run is undecided until
   * its decision deadline (expiry plus clock skew), so the count is taken from {@code now} minus
   * the skew.
   */
  long activeCount(Instant decisionHorizon) {
    return jdbc.sql(
            """
            select count(*) from omega_handoff_run
            where state in ('SUBMITTING', 'PENDING') and expires_at >= :horizon
            """)
        .param("horizon", Timestamp.from(decisionHorizon))
        .query(Long.class)
        .single();
  }

  void insert(
      UUID runId,
      String experiment,
      String requestSha256,
      String submittedBy,
      int maxN,
      String state,
      Instant createdAt,
      Instant expiresAt) {
    jdbc.sql(
            """
            insert into omega_handoff_run (run_id, experiment, request_sha256, submitted_by,
                                           max_n, state, created_at, expires_at)
            values (:id, :experiment, :digest, :by, :maxN, :state, :created, :expires)
            """)
        .param("id", runId)
        .param("experiment", experiment)
        .param("digest", requestSha256)
        .param("by", submittedBy)
        .param("maxN", maxN)
        .param("state", state)
        .param("created", Timestamp.from(createdAt))
        .param("expires", Timestamp.from(expiresAt))
        .update();
  }

  /** Moves a run from one of the expected states to another. False if the state had moved on. */
  boolean transition(UUID runId, Set<String> from, String to) {
    return jdbc.sql(
                """
                update omega_handoff_run set state = :to
                where run_id = :id and state in (:from)
                """)
            .param("to", to)
            .param("id", runId)
            .param("from", from)
            .update()
        == 1;
  }

  /**
   * Decides a published run exactly once: state to TERMINAL and the outcome written together, only
   * while the run is PENDING, meaning published and audited. A reserved run cannot be decided,
   * because its publish and audit have not finished. False if another writer decided it first; that
   * decision stands.
   */
  boolean decide(UUID runId, Outcome outcome) {
    return jdbc.sql(
                """
                update omega_handoff_run
                set state = 'TERMINAL', outcome_state = :state, outcome_reason = :reason,
                    outcome_n = :n, outcome_engine = :engine, outcome_verified = :verified,
                    outcome_envelope_sha256 = :envelope, outcome_signed_at = :signed,
                    decided_at = :decided
                where run_id = :id and state = 'PENDING'
                """)
            .param("state", outcome.state())
            .param("reason", outcome.reason())
            .param("n", outcome.n())
            .param("engine", outcome.engine())
            .param("verified", outcome.verified())
            .param("envelope", outcome.envelopeSha256())
            .param("signed", outcome.signedAt() == null ? null : Timestamp.from(outcome.signedAt()))
            .param("decided", Timestamp.from(outcome.decidedAt()))
            .param("id", runId)
            .update()
        == 1;
  }

  /** Published runs not yet decided, for reconciliation before capacity is counted. */
  List<Run> openPending(int limit) {
    return jdbc.sql(
            """
            select * from omega_handoff_run
            where state = 'PENDING' order by created_at limit :limit
            """)
        .param("limit", limit)
        .query(this::mapRun)
        .list();
  }

  /** Reserved runs older than the grace period whose publish did not finish. */
  List<Run> submittingBefore(Timestamp cutoff, int limit) {
    return jdbc.sql(
            """
            select * from omega_handoff_run
            where state = 'SUBMITTING' and created_at < :cutoff
            order by created_at limit :limit
            """)
        .param("cutoff", cutoff)
        .param("limit", limit)
        .query(this::mapRun)
        .list();
  }

  /** Runs past retention whose request file should be removed. */
  List<Run> closableBefore(Instant cutoff, int limit) {
    return jdbc.sql(
            """
            select * from omega_handoff_run
            where state in ('PENDING', 'TERMINAL', 'FAILED') and expires_at < :cutoff
            order by expires_at limit :limit
            """)
        .param("cutoff", Timestamp.from(cutoff))
        .param("limit", limit)
        .query(this::mapRun)
        .list();
  }

  Optional<Run> find(UUID runId) {
    return jdbc.sql("select * from omega_handoff_run where run_id = :id")
        .param("id", runId)
        .query(this::mapRun)
        .optional();
  }

  private Run mapRun(ResultSet rs, int n) throws SQLException {
    Optional<Outcome> outcome =
        rs.getString("outcome_state") == null
            ? Optional.empty()
            : Optional.of(
                new Outcome(
                    rs.getString("outcome_state"),
                    rs.getString("outcome_reason"),
                    rs.getString("outcome_n"),
                    rs.getString("outcome_engine"),
                    rs.getBoolean("outcome_verified"),
                    rs.getString("outcome_envelope_sha256"),
                    rs.getTimestamp("outcome_signed_at") == null
                        ? null
                        : rs.getTimestamp("outcome_signed_at").toInstant(),
                    rs.getTimestamp("decided_at").toInstant()));
    return new Run(
        rs.getObject("run_id", UUID.class),
        rs.getString("experiment"),
        rs.getString("request_sha256"),
        rs.getString("submitted_by"),
        rs.getInt("max_n"),
        rs.getString("state"),
        rs.getTimestamp("created_at").toInstant(),
        rs.getTimestamp("expires_at").toInstant(),
        outcome);
  }
}
