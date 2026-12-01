package com.auratrade.platform.lifecycle;

import com.auratrade.platform.jobs.ExecutionJobService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/** Persistent, auditable human decisions after a strategy's historical validation. */
@Service
public class StrategyLifecycleService {
  public record Lifecycle(
      UUID id,
      String strategyId,
      String strategyRef,
      UUID validationJobId,
      String status,
      String approvedBy,
      String approvalNote,
      Instant approvedAt,
      String deployedBy,
      String deploymentNote,
      Instant deployedAt,
      Instant updatedAt,
      String versionHash,
      Long paperAccountId) {}

  private final JdbcClient jdbc;
  private final ExecutionJobService jobs;

  public StrategyLifecycleService(JdbcClient jdbc, ExecutionJobService jobs) {
    this.jdbc = jdbc;
    this.jobs = jobs;
  }

  public List<Lifecycle> list(String strategyId) {
    return jdbc.sql(
            """
            select id, strategy_id, strategy_ref, validation_job_id, status, approved_by,
                   approval_note, approved_at, deployed_by, deployment_note, deployed_at, updated_at,
                   version_hash, paper_account_id
            from strategy_lifecycle where strategy_id=:strategy order by updated_at desc
            """)
        .param("strategy", strategyId)
        .query(StrategyLifecycleService::lifecycle)
        .list();
  }

  @Transactional
  public Lifecycle approve(String strategyId, UUID validationJobId, String actor, String note) {
    requireText(actor, "approvedBy");
    requireText(note, "approvalNote");
    ExecutionJobService.Snapshot job = jobs.get(validationJobId);
    if (!"STRATEGY_VALIDATION".equals(job.type())
        || job.status() != ExecutionJobService.Status.COMPLETED
        || job.result() == null) {
      throw new IllegalStateException("Approval requires a completed strategy-validation job.");
    }
    JsonNode result = job.result();
    JsonNode passed = result.get("passed");
    JsonNode strategyRefNode = result.get("strategy");
    String strategyRef = strategyRefNode == null ? null : strategyRefNode.asString();
    if (passed == null || !passed.asBoolean(false)) {
      throw new IllegalStateException("This validation report did not pass the strategy gate.");
    }
    if (strategyRef == null || !strategyRef.startsWith(strategyId + "@")) {
      throw new IllegalArgumentException(
          "Validation job does not belong to strategy " + strategyId);
    }
    Instant now = Instant.now();
    UUID id = UUID.randomUUID();
    String versionHash = versionHash(strategyRef, result.toString());
    jdbc.sql(
            """
            insert into strategy_lifecycle
              (id, strategy_id, strategy_ref, validation_job_id, status, approved_by,
               approval_note, approved_at, updated_at, version_hash)
            values (:id,:strategy,:ref,:job,'APPROVED',:actor,:note,:now,:now,:hash)
            """)
        .param("id", id)
        .param("strategy", strategyId)
        .param("ref", strategyRef)
        .param("job", validationJobId)
        .param("actor", actor)
        .param("note", note)
        .param("now", Timestamp.from(now))
        .param("hash", versionHash)
        .update();
    event(id, null, "APPROVED", actor, note, now);
    return find(id);
  }

  @Transactional
  public Lifecycle deploy(UUID lifecycleId, long paperAccountId, String actor, String note) {
    requireText(actor, "deployedBy");
    requireText(note, "deploymentNote");
    if (paperAccountId <= 0) {
      throw new IllegalArgumentException("an existing paperAccountId is required");
    }
    boolean activeAccount =
        jdbc.sql("select exists(select 1 from paper_account where id=:id and active=true)")
            .param("id", paperAccountId)
            .query(Boolean.class)
            .single();
    if (!activeAccount) {
      throw new IllegalArgumentException(
          "paper account " + paperAccountId + " does not exist or is inactive");
    }
    Lifecycle current = find(lifecycleId);
    if (!"APPROVED".equals(current.status())) {
      throw new IllegalStateException(
          "Only an approved strategy version can be registered for paper trading.");
    }
    Instant now = Instant.now();
    int changed =
        jdbc.sql(
                """
                update strategy_lifecycle set status='PAPER_TRADING', deployed_by=:actor,
                  deployment_note=:note, deployed_at=:now, updated_at=:now, paper_account_id=:account
                where id=:id and status='APPROVED' and paper_account_id is null
                """)
            .param("actor", actor)
            .param("note", note)
            .param("now", Timestamp.from(now))
            .param("id", lifecycleId)
            .param("account", paperAccountId)
            .update();
    if (changed != 1) {
      throw new IllegalStateException(
          "Strategy lifecycle or paper-account binding changed; refresh and retry.");
    }
    event(lifecycleId, "APPROVED", "PAPER_TRADING", actor, note, now);
    return find(lifecycleId);
  }

  private Lifecycle find(UUID id) {
    return jdbc.sql(
            """
            select id, strategy_id, strategy_ref, validation_job_id, status, approved_by,
                   approval_note, approved_at, deployed_by, deployment_note, deployed_at, updated_at,
                   version_hash, paper_account_id
            from strategy_lifecycle where id=:id
            """)
        .param("id", id)
        .query(StrategyLifecycleService::lifecycle)
        .optional()
        .orElseThrow(() -> new IllegalArgumentException("Unknown strategy lifecycle " + id));
  }

  private static Lifecycle lifecycle(java.sql.ResultSet rs, int n)
      throws java.sql.SQLException {
    return new Lifecycle(
        rs.getObject(1, UUID.class),
        rs.getString(2),
        rs.getString(3),
        rs.getObject(4, UUID.class),
        rs.getString(5),
        rs.getString(6),
        rs.getString(7),
        rs.getTimestamp(8).toInstant(),
        rs.getString(9),
        rs.getString(10),
        rs.getTimestamp(11) == null ? null : rs.getTimestamp(11).toInstant(),
        rs.getTimestamp(12).toInstant(),
        rs.getString(13),
        rs.getObject(14, Long.class));
  }

  private void event(UUID id, String from, String to, String actor, String note, Instant at) {
    jdbc.sql(
            """
            insert into strategy_lifecycle_event(lifecycle_id,from_status,to_status,actor,note,created_at)
            values (:id,:from,:to,:actor,:note,:at)
            """)
        .param("id", id)
        .param("from", from)
        .param("to", to)
        .param("actor", actor)
        .param("note", note)
        .param("at", Timestamp.from(at))
        .update();
  }

  private static String versionHash(String strategyRef, String validationResult) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256")
              .digest((strategyRef + "\n" + validationResult).getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException("SHA-256 is unavailable", impossible);
    }
  }

  private static void requireText(String value, String field) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(field + " is required");
    }
  }
}
