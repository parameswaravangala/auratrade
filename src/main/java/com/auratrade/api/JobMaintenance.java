package com.auratrade.api;

import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.jobs.ScheduledJob;
import java.security.Principal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("dev")
@RequestMapping("/api/v1/jobs/maintenance")
class JobMaintenance {
  record Change(Long revision, Integer minutes, String reason) {}

  /** {@code untilTurnedOn}: a hold without an end, which only an owner releases. */
  record Policy(
      String name,
      long revision,
      Instant until,
      boolean active,
      boolean untilTurnedOn,
      String actor,
      String reason) {}

  /** Asks for a hold without an end. */
  static final int UNTIL_TURNED_ON = -1;

  /** How a hold without an end is stored, so that the runner needs no second rule. */
  static final Instant NO_END = Instant.parse("9999-12-31T00:00:00Z");

  private final JdbcClient jdbc;
  private final AuditLog audit;
  private final Clock clock;
  private final TransactionTemplate tx;
  private final List<String> names;

  JobMaintenance(
      JdbcClient jdbc,
      AuditLog audit,
      Clock clock,
      PlatformTransactionManager manager,
      List<ScheduledJob> jobs) {
    this.jdbc = jdbc;
    this.audit = audit;
    this.clock = clock;
    this.tx = new TransactionTemplate(manager);
    names = jobs.stream().map(ScheduledJob::name).sorted().toList();
  }

  private Policy read(String name, boolean lock) {
    Instant now = clock.instant();
    return jdbc.sql(
            "select * from job_maintenance where job_name=:name" + (lock ? " for update" : ""))
        .param("name", name)
        .query((rs, i) -> {
          Timestamp t = rs.getTimestamp("until_at");
          Instant until = t == null ? null : t.toInstant();
          return policy(
              name,
              rs.getLong("revision"),
              until,
              now,
              rs.getString("changed_by"),
              rs.getString("reason"));
        })
        .optional()
        .orElse(new Policy(name, 0, null, false, false, null, null));
  }

  private static Policy policy(
      String name, long revision, Instant until, Instant now, String actor, String reason) {
    boolean active = until != null && until.isAfter(now);
    boolean endless = NO_END.equals(until);
    return new Policy(name, revision, endless ? null : until, active, endless, actor, reason);
  }

  @GetMapping
  List<Policy> policies() {
    return jdbc.sql(
            "select job_name,revision,until_at,changed_by,reason from job_maintenance order by job_name")
        .query((rs, i) -> {
          Timestamp t = rs.getTimestamp("until_at");
          Instant until = t == null ? null : t.toInstant();
          return policy(
              rs.getString("job_name"),
              rs.getLong("revision"),
              until,
              clock.instant(),
              rs.getString("changed_by"),
              rs.getString("reason"));
        })
        .list();
  }

  @PostMapping("/{name}")
  Policy update(@PathVariable String name, @RequestBody Change input, Principal actor) {
    if (!names.contains(name))
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown job");
    String reason = input.reason() == null ? "" : input.reason().strip();
    if (input.revision() == null
        || input.minutes() == null
        || !Set.of(UNTIL_TURNED_ON, 0, 15, 60, 240).contains(input.minutes())
        || reason.length() < 3
        || reason.length() > 240
        || reason.chars().anyMatch(Character::isISOControl))
      throw new ResponseStatusException(
          HttpStatus.BAD_REQUEST, "Choose a duration and enter a reason of 3–240 characters.");
    return tx.execute(status -> {
      Policy before = read(name, true);
      if (before.revision() != input.revision() || (input.minutes() == 0 && !before.active()))
        throw stale();
      Instant until =
          switch (input.minutes()) {
            case 0 -> null;
            case UNTIL_TURNED_ON -> NO_END;
            default -> clock.instant().plus(input.minutes(), ChronoUnit.MINUTES);
          };
      int saved =
          jdbc.sql(
                  """
                  insert into job_maintenance(job_name,revision,until_at,changed_by,reason)
                  values(:name,1,:until,:actor,:reason)
                  on conflict(job_name) do update set revision=job_maintenance.revision+1,
                    until_at=excluded.until_at,changed_by=excluded.changed_by,reason=excluded.reason
                  where job_maintenance.revision=:revision
                  """)
              .param("name", name)
              .param("until", until == null ? null : Timestamp.from(until))
              .param("actor", actor.getName())
              .param("reason", reason)
              .param("revision", input.revision())
              .update();
      if (saved != 1) throw stale();
      Policy after = read(name, false);
      audit.record(
          actor.getName(),
          until == null ? "JOB_RESUMED" : NO_END.equals(until) ? "JOB_TURNED_OFF" : "JOB_PAUSED",
          "JOB",
          name,
          null,
          AuditLog.details(
              "reason",
              reason,
              "previousUntil",
              end(before),
              "until",
              end(after),
              "revision",
              after.revision()));
      return after;
    });
  }

  private static String end(Policy p) {
    return p.untilTurnedOn() ? "until turned on" : String.valueOf(p.until());
  }

  private static ResponseStatusException stale() {
    return new ResponseStatusException(
        HttpStatus.CONFLICT, "The schedule changed. Refresh before editing it again.");
  }
}
