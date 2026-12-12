package com.auratrade.news;

import com.auratrade.platform.audit.AuditLog;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SpecialistValidationControl {
  public record Setting(boolean enabled, OffsetDateTime changedAt, String changedBy) {}

  private final JdbcClient jdbc;
  private final AuditLog audit;
  private final Clock clock;

  SpecialistValidationControl(JdbcClient jdbc, AuditLog audit, Clock clock) {
    this.jdbc = jdbc;
    this.audit = audit;
    this.clock = clock;
  }

  public Setting setting() {
    return read("");
  }

  @Transactional
  public Setting setEnabled(boolean enabled, String actor) {
    Setting previous = read(" for update");
    if (previous.enabled() == enabled) {
      return previous;
    }
    OffsetDateTime changedAt = clock.instant().atOffset(ZoneOffset.UTC);
    jdbc.sql(
            """
            update specialist_validation_control
               set enabled = :enabled, changed_at = :changedAt, changed_by = :actor
             where singleton
            """)
        .param("enabled", enabled)
        .param("changedAt", changedAt)
        .param("actor", actor)
        .update();
    audit.record(
        actor,
        "AUTOMATIC_SPECIALIST_VALIDATION_CHANGED",
        "SPECIALIST_VALIDATION",
        "automatic",
        null,
        AuditLog.details("from", previous.enabled(), "to", enabled));
    return new Setting(enabled, changedAt, actor);
  }

  private Setting read(String lock) {
    return jdbc.sql(
            "select enabled, changed_at, changed_by from specialist_validation_control where singleton"
                + lock)
        .query((rs, row) ->
            new Setting(
                rs.getBoolean("enabled"),
                rs.getObject("changed_at", OffsetDateTime.class),
                rs.getString("changed_by")))
        .single();
  }
}
