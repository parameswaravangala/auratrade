package com.auratrade.platform.autonomy;

import com.auratrade.platform.audit.AuditLog;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The autonomy switches (ADR 0076): one master switch and one per paper account. An account is
 * autonomous only while both are on; everything starts off. Each change is recorded. Lives in the
 * shared kernel so the paper broker and the watchlist can ask without depending on each other.
 */
public class AutonomySwitches {

  public record Switch(boolean enabled, Instant changedAt, String changedBy, String note) {}

  public record Event(
      long id, Long accountId, boolean enabled, Instant changedAt, String changedBy, String note) {}

  private final JdbcClient jdbc;
  private final TransactionTemplate tx;

  /** Recorded as the note on account switches the platform switch turned off. */
  public static final String PLATFORM_OFF = "platform switch off";

  private final Clock clock;
  private final ApplicationEventPublisher events;
  private final AuditLog audit;

  public AutonomySwitches(
      JdbcClient jdbc,
      TransactionTemplate tx,
      Clock clock,
      ApplicationEventPublisher events,
      AuditLog audit) {
    this.audit = audit;
    this.jdbc = jdbc;
    this.tx = tx;
    this.clock = clock;
    this.events = events;
  }

  public Switch master() {
    return jdbc.sql("select enabled, changed_at, changed_by, note from autonomy_master")
        .query(
            (rs, n) -> sw(rs.getBoolean(1), rs.getTimestamp(2), rs.getString(3), rs.getString(4)))
        .single();
  }

  /** Accounts that have ever had their switch set; absent means off. */
  public Map<Long, Switch> accounts() {
    return jdbc
        .sql("select account_id, enabled, changed_at, changed_by, note from paper_account_autonomy")
        .query((rs, n) ->
            Map.entry(
                rs.getLong(1),
                sw(rs.getBoolean(2), rs.getTimestamp(3), rs.getString(4), rs.getString(5))))
        .list()
        .stream()
        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  /** True only while the master switch and this account's switch are both on. */
  public boolean isAutonomous(long accountId) {
    return jdbc.sql(
            """
            select coalesce((select enabled from autonomy_master), false)
               and coalesce((select enabled from paper_account_autonomy
                              where account_id = :id), false)
            """)
        .param("id", accountId)
        .query(Boolean.class)
        .single();
  }

  /**
   * Turns the platform switch on or off (ADR 0079). Off turns every account switch off too (each
   * change recorded, reason "platform switch off") and locks them until it is on again. On turns no
   * account on: each holder decides. Listeners of {@link PlatformAutonomyChanged} run in the same
   * transaction.
   */
  public Switch setMaster(boolean enabled, String by, String note) {
    String who = who(by);
    Instant now = clock.instant();
    tx.executeWithoutResult(s -> {
      jdbc.sql(
              "update autonomy_master set enabled = :e, changed_at = :t, changed_by = :by,"
                  + " note = :note")
          .param("e", enabled)
          .param("t", Timestamp.from(now))
          .param("by", who)
          .param("note", clean(note))
          .update();
      event(null, enabled, now, who, note);
      audit.record(
          who,
          enabled ? "AUTONOMY_PLATFORM_ON" : "AUTONOMY_PLATFORM_OFF",
          "PLATFORM",
          null,
          null,
          AuditLog.details("note", clean(note)));
      List<Long> turnedOff = List.of();
      if (!enabled) {
        // Lock order for this switch-off and for setAccount(enable): master, then paper accounts in
        // id order (here), then autonomy rows and events. Locking the account rows first means a
        // transaction that already holds an account (a lifecycle transition or holder change)
        // finishes before this switch-off touches that account's switch, instead of inverting the
        // order and deadlocking. Other writers of these rows are not yet audited (Q-007 open item).
        jdbc.sql(
                """
                select id from paper_account
                 where id in (select account_id from paper_account_autonomy where enabled)
                 order by id for update
                """)
            .query(Long.class)
            .list();
        turnedOff =
            jdbc.sql(
                    """
                    update paper_account_autonomy set enabled = false, changed_at = :t,
                           changed_by = :by, note = :note
                     where enabled returning account_id
                    """)
                .param("t", Timestamp.from(now))
                .param("by", who)
                .param("note", PLATFORM_OFF)
                .query(Long.class)
                .list();
        for (Long id : turnedOff) {
          event(id, false, now, who, PLATFORM_OFF);
          audit.record(
              who,
              "AUTONOMY_ACCOUNT_OFF",
              "PAPER_ACCOUNT",
              id,
              id,
              AuditLog.details("note", PLATFORM_OFF));
        }
      }
      events.publishEvent(new PlatformAutonomyChanged(enabled, who, turnedOff));
    });
    return master();
  }

  /**
   * @throws IllegalArgumentException when no paper account has this id
   */
  public Switch setAccount(long accountId, boolean enabled, String by, String note) {
    String who = who(by);
    Instant now = clock.instant();
    tx.executeWithoutResult(s -> {
      // Enable takes the master lock first, then the account lock. Disable takes only the
      // account lock so lifecycle transitions already holding that lock never invert the order.
      boolean masterEnabled = !enabled || lockMasterForDecision(jdbc);
      String status =
          jdbc.sql(
                  """
                  select case when reset_hold is null then status else 'HELD (reset)' end
                  from paper_account where id = :id for update
                  """)
              .param("id", accountId)
              .query(String.class)
              .optional()
              .orElseThrow(
                  () -> new IllegalArgumentException("no paper account has the id " + accountId));
      if (enabled && !status.equals("ACTIVE")) {
        throw new IllegalStateException(
            "The account is " + status + "; only an ACTIVE account can be autonomous.");
      }
      if (!masterEnabled) {
        throw new IllegalStateException(
            "The platform autonomy switch is off, so account switches are locked off. Ask the owner"
                + " to turn it on first.");
      }
      jdbc.sql(
              """
              insert into paper_account_autonomy (account_id, enabled, changed_at,
                  changed_by, note)
              values (:id, :e, :t, :by, :note)
              on conflict (account_id) do update set enabled = excluded.enabled,
                  changed_at = excluded.changed_at, changed_by = excluded.changed_by,
                  note = excluded.note
              """)
          .param("id", accountId)
          .param("e", enabled)
          .param("t", Timestamp.from(now))
          .param("by", who)
          .param("note", clean(note))
          .update();
      event(accountId, enabled, now, who, note);
      audit.record(
          who,
          enabled ? "AUTONOMY_ACCOUNT_ON" : "AUTONOMY_ACCOUNT_OFF",
          "PAPER_ACCOUNT",
          accountId,
          accountId,
          AuditLog.details("note", clean(note)));
      if (!enabled) {
        withdrawAutomaticApprovals(accountId, who);
      }
    });
    return accounts().get(accountId);
  }

  /** Shared master fence; caller must hold a database transaction through the decision. */
  public static boolean lockMasterForDecision(JdbcClient jdbc) {
    return jdbc.sql("select enabled from autonomy_master for share").query(Boolean.class).single();
  }

  /** Account state and switch must be read while the caller holds the account row lock. */
  public static boolean accountEnabledForDecision(JdbcClient jdbc, long accountId) {
    return jdbc.sql(
            """
            select coalesce((select enabled from paper_account_autonomy where account_id=:id),
                            false)
            """)
        .param("id", accountId)
        .query(Boolean.class)
        .single();
  }

  private void withdrawAutomaticApprovals(long accountId, String actor) {
    String reason = "automatic approval withdrawn: account autonomy switched off";
    List<Long> orders =
        jdbc.sql(
                """
                update paper_order
                set status='PROPOSED', decided_at=null, decided_by=null,
                    approved_quantity=null, limit_price=null, status_note=:reason
                where account_id=:id and status='APPROVED' and decided_by='autonomous'
                returning id
                """)
            .param("id", accountId)
            .param("reason", reason)
            .query(Long.class)
            .list();
    for (long orderId : orders) {
      audit.record(
          actor,
          "ORDER_RETURNED_TO_PROPOSED",
          "PAPER_ORDER",
          orderId,
          accountId,
          AuditLog.details("reason", reason));
    }
  }

  /** Newest first. */
  public List<Event> events(int limit) {
    return jdbc.sql(
            """
            select id, account_id, enabled, changed_at, changed_by, note
            from autonomy_switch_event order by changed_at desc, id desc limit :limit
            """)
        .param("limit", Math.max(1, Math.min(limit, 500)))
        .query((rs, n) ->
            new Event(
                rs.getLong(1),
                (Long) rs.getObject(2, Long.class),
                rs.getBoolean(3),
                rs.getTimestamp(4).toInstant(),
                rs.getString(5),
                rs.getString(6)))
        .list();
  }

  private void event(Long accountId, boolean enabled, Instant now, String by, String note) {
    jdbc.sql(
            """
            insert into autonomy_switch_event (account_id, enabled, changed_at, changed_by, note)
            values (:id, :e, :t, :by, :note)
            """)
        .param("id", accountId)
        .param("e", enabled)
        .param("t", Timestamp.from(now))
        .param("by", by)
        .param("note", clean(note))
        .update();
  }

  private static Switch sw(boolean enabled, Timestamp at, String by, String note) {
    return new Switch(enabled, at.toInstant(), by, note);
  }

  private static String who(String by) {
    if (by == null || by.isBlank()) {
      throw new IllegalArgumentException("say who changed the switch");
    }
    return by.strip();
  }

  private static String clean(String note) {
    if (note == null || note.isBlank()) {
      return null;
    }
    String n = note.strip();
    if (n.length() > 500) {
      throw new IllegalArgumentException("note is longer than 500 characters");
    }
    return n;
  }
}
