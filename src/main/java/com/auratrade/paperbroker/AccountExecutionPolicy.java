package com.auratrade.paperbroker;

import com.auratrade.platform.audit.AuditLog;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Opt-in entry policy; existing master and account autonomy switches remain authoritative. */
@Service
public class AccountExecutionPolicy {
  public enum Style {
    SWING,
    INTRADAY
  }

  public enum EntrySource {
    LEGACY_SCREEN,
    RECOMMENDATION_PREVIEW
  }

  public record Policy(
      long accountId,
      Style tradingStyle,
      EntrySource entrySource,
      int revision,
      Instant changedAt,
      String changedBy) {}

  private final JdbcClient jdbc;
  private final AuditLog audit;
  private final Clock clock;

  public AccountExecutionPolicy(JdbcClient jdbc, AuditLog audit, Clock clock) {
    this.jdbc = jdbc;
    this.audit = audit;
    this.clock = clock;
  }

  public Policy get(long accountId) {
    return jdbc.sql(
            """
            select a.id, coalesce(p.trading_style,'SWING'),
                   coalesce(p.entry_source,'LEGACY_SCREEN'), coalesce(p.revision,0),
                   p.changed_at,p.changed_by
            from paper_account a left join paper_account_execution_policy p on p.account_id=a.id
            where a.id=:id
            """)
        .param("id", accountId)
        .query((rs, n) ->
            new Policy(
                rs.getLong(1),
                Style.valueOf(rs.getString(2)),
                EntrySource.valueOf(rs.getString(3)),
                rs.getInt(4),
                rs.getTimestamp(5) == null ? null : rs.getTimestamp(5).toInstant(),
                rs.getString(6)))
        .optional()
        .orElseThrow(() -> new AccountAccess.NotFound("paper account " + accountId));
  }

  static boolean legacyEntries(JdbcClient jdbc, long accountId) {
    return jdbc.sql(
            """
            select coalesce((select entry_source='LEGACY_SCREEN'
                from paper_account_execution_policy where account_id=:id),true)
            """)
        .param("id", accountId)
        .query(Boolean.class)
        .single();
  }

  @Transactional
  public Policy change(
      long accountId, Style style, EntrySource source, int expectedRevision, String actor) {
    validate(style, source);
    String status =
        jdbc.sql("select status from paper_account where id=:id for update")
            .param("id", accountId)
            .query(String.class)
            .optional()
            .orElseThrow(() -> new AccountAccess.NotFound("paper account " + accountId));
    Policy before = get(accountId);
    if (expectedRevision != before.revision()) {
      throw new IllegalStateException("account execution policy changed; refresh and retry");
    }
    if (!"ACTIVE".equals(status)) {
      throw new IllegalStateException("only active accounts can change execution policy");
    }
    if (before.tradingStyle() == style && before.entrySource() == source) return before;
    boolean busy =
        jdbc.sql(
                """
                select exists(select 1 from paper_position where account_id=:id)
                    or exists(select 1 from paper_order where account_id=:id
                              and status in ('PROPOSED','APPROVED'))
                    or exists(select 1 from paper_account_autonomy where account_id=:id and enabled)
                """)
            .param("id", accountId)
            .query(Boolean.class)
            .single();
    if (busy) {
      throw new IllegalStateException(
          "disable account autonomy and resolve positions and open orders first");
    }
    jdbc.sql(
            """
            insert into paper_account_execution_policy
              (account_id,trading_style,entry_source,revision,changed_at,changed_by)
            values (:id,:style,:source,:revision,:at,:by)
            on conflict (account_id) do update set trading_style=excluded.trading_style,
              entry_source=excluded.entry_source,revision=excluded.revision,
              changed_at=excluded.changed_at,changed_by=excluded.changed_by
            """)
        .param("id", accountId)
        .param("style", style.name())
        .param("source", source.name())
        .param("revision", before.revision() + 1)
        .param("at", Timestamp.from(clock.instant()))
        .param("by", actor)
        .update();
    Policy after = get(accountId);
    audit.record(
        actor,
        "ACCOUNT_EXECUTION_POLICY_CHANGED",
        "PAPER_ACCOUNT",
        accountId,
        accountId,
        AuditLog.details("before", before, "after", after));
    return after;
  }

  static void validate(Style style, EntrySource source) {
    if (style == null || source == null) {
      throw new IllegalArgumentException("trading style and entry source are required");
    }
    if (style == Style.INTRADAY && source == EntrySource.LEGACY_SCREEN) {
      throw new IllegalArgumentException("legacy screen execution supports swing only");
    }
  }
}
