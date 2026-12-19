package com.auratrade.paperbroker;

import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.time.MarketZones;
import com.auratrade.screener.ScreenerService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Edits an account's trading settings as a new version (ADR 0079 slice 5), for that account only,
 * effective from the next trading session: never backdated, never in the middle of a session. Open
 * positions keep their stop and the holding limit they were bought under. Choosing another screen
 * is the opt-in to another strategy; nothing changes an account by itself.
 */
public class AccountSettingsService {

  /**
   * A change; null fields keep the current value. Percentages are entered as percent, as when an
   * account is opened: riskPct 1 means 1% of equity per trade.
   */
  public record Edit(
      String screen,
      Integer maxPositions,
      BigDecimal riskPct,
      BigDecimal maxPositionPct,
      BigDecimal atrMultiple,
      Integer maxHold,
      Boolean regime,
      Integer slippageBps,
      String reason) {}

  private final PaperRepository repo;
  private final ScreenerService screener;
  private final TradingCalendar calendar;
  private final AuditLog audit;
  private final TransactionTemplate tx;
  private final Clock clock;
  private final PaperTestMarkers markers;

  public AccountSettingsService(
      PaperRepository repo,
      ScreenerService screener,
      TradingCalendar calendar,
      AuditLog audit,
      TransactionTemplate tx,
      Clock clock,
      PaperTestMarkers markers) {
    this.markers = markers;
    this.repo = repo;
    this.screener = screener;
    this.calendar = calendar;
    this.audit = audit;
    this.tx = tx;
    this.clock = clock;
  }

  /**
   * @throws IllegalArgumentException for a bad value, an unknown screen, no reason or no change
   * @throws IllegalStateException for a closed account
   */
  public AccountSettings.Version edit(long accountId, Edit e, String by) {
    PaperRepository.Account a =
        repo.account(accountId)
            .orElseThrow(() -> new IllegalArgumentException("no paper account " + accountId));
    if ("CLOSED".equals(a.status())) {
      throw new IllegalStateException("the account is closed; its settings are read-only");
    }
    if (e == null) {
      throw new IllegalArgumentException("say what to change");
    }
    String reason = e.reason() == null ? "" : e.reason().strip();
    if (reason.isEmpty() || reason.length() > 500) {
      throw new IllegalArgumentException(
          "write why (1 to 500 characters); it is kept with the version");
    }
    AccountSettings current = AccountSettings.of(a);
    AccountSettings next = merge(current, e);
    String problem = next.problem();
    if (problem != null) {
      throw new IllegalArgumentException(problem);
    }
    if (!RadarEntries.isRadar(next.screen())
        && screener.definitions().stream().noneMatch(s -> s.name().equals(next.screen()))) {
      throw new IllegalArgumentException("unknown screen '" + next.screen() + "'");
    }
    List<AccountSettings.Change> changes = current.changesTo(next);
    if (changes.isEmpty()) {
      throw new IllegalArgumentException("nothing changed");
    }
    LocalDate today = LocalDate.now(clock.withZone(MarketZones.IST));
    LocalDate from = calendar.nextTradingDay(today);
    if (from.isBefore(a.startedOn())) {
      from = a.startedOn();
    }
    LocalDate effective = from;
    return tx.execute(s -> {
      // OM-27: re-check the marker under the account lock before the version is written.
      markers.requireLocked(accountId, null);
      int version =
          repo.insertSettingsVersion(accountId, next, effective, reason, by, clock.instant());
      audit.record(
          by,
          "SETTINGS_CHANGED",
          "PAPER_ACCOUNT",
          accountId,
          accountId,
          AuditLog.details(
              "version", version,
              "effectiveFrom", effective.toString(),
              "changes", changes,
              "reason", reason));
      return repo.settingsVersions(accountId).stream()
          .filter(v -> v.version() == version)
          .findFirst()
          .orElseThrow();
    });
  }

  /** {@code current} with the edit's non-null fields; percentages in the edit are percent. */
  public static AccountSettings merge(AccountSettings current, Edit e) {
    return new AccountSettings(
        e.screen() == null ? current.screen() : e.screen().strip(),
        e.maxPositions() == null ? current.maxPositions() : e.maxPositions(),
        e.riskPct() == null ? current.riskPerTrade() : e.riskPct().movePointLeft(2),
        e.maxPositionPct() == null ? current.maxPosition() : e.maxPositionPct().movePointLeft(2),
        e.atrMultiple() == null ? current.atrMultiple() : e.atrMultiple(),
        e.maxHold() == null ? current.maxHoldSessions() : e.maxHold(),
        e.regime() == null ? current.regimeFilter() : e.regime(),
        e.slippageBps() == null ? current.slippageBps() : e.slippageBps());
  }

  public List<AccountSettings.Version> versions(long accountId) {
    return repo.settingsVersions(accountId);
  }

  /** Screens an account may run, and the Radar (ADR 0071), for the settings form. */
  public List<ScreenerService.ScreenInfo> screens() {
    var all = new java.util.ArrayList<>(screener.screens());
    all.add(RadarEntries.INFO);
    return List.copyOf(all);
  }
}
