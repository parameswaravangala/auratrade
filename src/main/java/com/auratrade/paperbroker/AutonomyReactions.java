package com.auratrade.paperbroker;

import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.autonomy.PlatformAutonomyChanged;
import com.auratrade.platform.notifications.NotificationKind;
import com.auratrade.platform.notifications.Notifications;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * What the platform autonomy switch does to paper accounts (ADR 0079), in the switch change's own
 * transaction. Off: every approval the paper job made as {@code autonomous} that has not filled
 * goes back to PROPOSED, so a person decides it before the 09:15 IST deadline (fail closed), and
 * each affected holder is notified. On: holders are told they may turn their account on again.
 */
class AutonomyReactions {

  static final String WITHDRAWN = "automatic approval withdrawn: platform autonomy switched off";
  private static final Logger log = LoggerFactory.getLogger(AutonomyReactions.class);

  private final JdbcClient jdbc;
  private final Notifications notifications;
  private final AuditLog audit;

  AutonomyReactions(JdbcClient jdbc, Notifications notifications, AuditLog audit) {
    this.jdbc = jdbc;
    this.notifications = notifications;
    this.audit = audit;
  }

  @EventListener
  void on(PlatformAutonomyChanged change) {
    if (change.enabled()) {
      for (Holder h : holders(null)) {
        notifications.notify(
            h.userId(),
            NotificationKind.PLATFORM_AUTONOMY_ON,
            "Autonomous paper trading is on again. Autonomy for "
                + h.name()
                + " stays off until you turn it on.",
            "/v2/paper?account=" + h.accountId());
      }
      return;
    }
    List<long[]> rows =
        jdbc.sql(
                """
                update paper_order
                   set status = 'PROPOSED', decided_at = null, decided_by = null,
                       approved_quantity = null, limit_price = null, status_note = :note
                 where status = 'APPROVED' and decided_by = :auto
                   -- a held account's approvals were withdrawn when its reset started (ADR 0090)
                   and account_id not in (select id from paper_account where reset_hold is not null)
                returning id, account_id
                """)
            .param("note", WITHDRAWN)
            .param("auto", PaperTradingService.AUTONOMOUS)
            .query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)})
            .list();
    List<Long> reverted = rows.stream().map(r -> r[1]).toList();
    for (long[] r : rows) {
      audit.record(
          change.by(),
          "ORDER_RETURNED_TO_PROPOSED",
          "PAPER_ORDER",
          r[0],
          r[1],
          AuditLog.details("reason", WITHDRAWN));
    }
    Map<Long, Integer> perAccount = new LinkedHashMap<>();
    reverted.forEach(a -> perAccount.merge(a, 1, Integer::sum));
    if (!reverted.isEmpty()) {
      log.warn(
          "Platform autonomy off: {} automatic approvals back to PROPOSED in accounts {}",
          reverted.size(),
          perAccount.keySet());
    }
    TreeSet<Long> affected = new TreeSet<>(change.accountsTurnedOff());
    affected.addAll(perAccount.keySet());
    for (Holder h : holders(affected)) {
      int n = perAccount.getOrDefault(h.accountId(), 0);
      notifications.notify(
          h.userId(),
          NotificationKind.PLATFORM_AUTONOMY_OFF,
          "The owner turned autonomous paper trading off. Autonomy for "
              + h.name()
              + " is off"
              + (n == 0
                  ? "."
                  : "; "
                      + n
                      + (n == 1 ? " order" : " orders")
                      + " approved automatically "
                      + (n == 1 ? "is" : "are")
                      + " back to proposed and need your decision before 09:15 IST."),
          "/v2/decision-desk?account=" + h.accountId());
    }
  }

  private record Holder(long accountId, String name, long userId) {}

  /** Holders of active accounts; only the given accounts when {@code only} is not null. */
  private List<Holder> holders(java.util.Collection<Long> only) {
    return jdbc
        .sql(
            """
            select id, name, holder_user_id from paper_account
             where active and holder_user_id is not null order by id
            """)
        .query((rs, n) -> new Holder(rs.getLong(1), rs.getString(2), rs.getLong(3)))
        .list()
        .stream()
        .filter(h -> only == null || only.contains(h.accountId()))
        .toList();
  }
}
