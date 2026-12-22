package com.auratrade.api;

import com.auratrade.operations.ShadowLearning;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.jobs.JobRunner;
import java.security.Principal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@RestController
@Profile({"dev", "restricted"})
@RequestMapping("/api/v1/operations/learning")
class ShadowLearningController {
  record Item(
      long id,
      long revision,
      LocalDate cutoff,
      Instant createdAt,
      JsonNode result,
      JsonNode policy,
      String decision,
      String reviewer,
      String reason,
      Instant reviewedAt) {}

  record History(boolean executionEnabled, ShadowLearning.Policy policy, List<Item> items) {}

  record Review(String decision, String reason) {}

  private final ShadowLearning job;
  private final JobRunner runner;
  private final JdbcClient db;
  private final AuditLog audit;
  private static final JsonMapper JSON = JsonMapper.builder().build();

  ShadowLearningController(ShadowLearning job, JobRunner runner, JdbcClient db, AuditLog audit) {
    this.job = job;
    this.runner = runner;
    this.db = db;
    this.audit = audit;
  }

  @GetMapping
  History recent(@RequestParam(required = false) Long before) {
    var rows =
        db.sql(
                """
                select e.id,e.revision,e.cutoff,e.created_at,e.result::text,c.settings::text,r.decision,r.reviewer,r.reason,r.reviewed_at
                from shadow_experiment e join workspace_config_revision c using(scope,revision) left join shadow_review r on r.experiment_id=e.id
                where e.id<:before order by e.id desc limit 20
                """)
            .param("before", before == null ? Long.MAX_VALUE : before)
            .query((r, i) ->
                new Item(
                    r.getLong(1),
                    r.getLong(2),
                    r.getObject(3, LocalDate.class),
                    r.getTimestamp(4).toInstant(),
                    JSON.readTree(r.getString(5)),
                    JSON.readTree(r.getString(6)),
                    r.getString(7),
                    r.getString(8),
                    r.getString(9),
                    r.getTimestamp(10) == null ? null : r.getTimestamp(10).toInstant()))
            .list();
    return new History(runner.executionEnabled(), job.policy(), rows);
  }

  @GetMapping("/{id}/observations")
  JsonNode data(@PathVariable long id) {
    return JSON.readTree(
        db.sql("select data::text from shadow_experiment where id=:id")
            .param("id", id)
            .query(String.class)
            .optional()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)));
  }

  @PostMapping("/{id}/review")
  @Transactional
  Review review(@PathVariable long id, @RequestBody Review input, Principal actor) {
    String reason = input.reason() == null ? "" : input.reason().strip();
    if (reason.length() < 3
        || reason.length() > 240
        || reason.chars().anyMatch(Character::isISOControl)
        || !("RETAIN".equals(input.decision()) || "REJECT".equals(input.decision())))
      throw new ResponseStatusException(
          HttpStatus.BAD_REQUEST, "Provide a decision and review reason.");
    int count =
        db.sql(
                """
                insert into shadow_review(experiment_id,decision,reviewer,reason)
                select id,:decision,:actor,:reason from shadow_experiment where id=:id and result->>'state' in ('LOWER_ERROR','NO_IMPROVEMENT')
                on conflict do nothing
                """)
            .param("id", id)
            .param("actor", actor.getName())
            .param("decision", input.decision())
            .param("reason", reason)
            .update();
    if (count == 0)
      throw new ResponseStatusException(
          HttpStatus.CONFLICT, "Experiment already reviewed or not fitted.");
    audit.record(
        actor.getName(),
        "EXPERIMENT_REVIEWED",
        "SHADOW_EXPERIMENT",
        Long.toString(id),
        null,
        AuditLog.details("decision", input.decision(), "reason", reason));
    return new Review(input.decision(), reason);
  }
}
