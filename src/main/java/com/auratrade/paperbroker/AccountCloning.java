package com.auratrade.paperbroker;

import com.auratrade.platform.audit.AuditLog;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * "Clone with changes" (ADR 0079 slice 6): a new paper account that starts from another account's
 * current settings with some changed, for a side-by-side comparison. It is opened like any account
 * (go-live criteria required, version 1 at opening, its own cash, positions and history); nothing
 * is copied but the settings and, unless replaced, the written go-live criteria. The holder and
 * autonomy are not copied: a new account starts with the owner and with autonomy off.
 */
public class AccountCloning {

  /**
   * @param name the new account's name (unique)
   * @param capital starting capital; null keeps the source's initial capital
   * @param goLiveCriteria null keeps the source's written criteria
   * @param startOn first session; null means the latest candle date, as when opening an account
   * @param changes settings to change; null fields keep the source's; its reason is ignored
   */
  public record Request(
      String name,
      BigDecimal capital,
      String goLiveCriteria,
      LocalDate startOn,
      AccountSettingsService.Edit changes) {}

  private final PaperRepository repo;
  private final PaperTradingService paper;
  private final AuditLog audit;
  private final JdbcClient jdbc;

  public AccountCloning(
      PaperRepository repo, PaperTradingService paper, AuditLog audit, JdbcClient jdbc) {
    this.repo = repo;
    this.paper = paper;
    this.audit = audit;
    this.jdbc = jdbc;
  }

  /**
   * @throws IllegalArgumentException for an unknown source, a missing or taken name, or a bad
   *     setting
   */
  public PaperRepository.Account cloneAccount(long sourceId, Request r, String by) {
    PaperRepository.Account source =
        repo.account(sourceId)
            .orElseThrow(() -> new IllegalArgumentException("no paper account " + sourceId));
    if (r == null || r.name() == null || r.name().isBlank()) {
      throw new IllegalArgumentException("name the new account");
    }
    String name = r.name().strip();
    if (repo.accounts().stream().anyMatch(a -> a.name().equalsIgnoreCase(name))) {
      throw new IllegalArgumentException("an account named '" + name + "' exists");
    }
    AccountSettings settings =
        r.changes() == null
            ? AccountSettings.of(source)
            : AccountSettingsService.merge(AccountSettings.of(source), r.changes());
    String problem = settings.problem();
    if (problem != null) {
      throw new IllegalArgumentException(problem);
    }
    BigDecimal capital = r.capital() == null ? source.initialCapital() : r.capital();
    if (capital.signum() <= 0) {
      throw new IllegalArgumentException("capital must be positive");
    }
    PaperRepository.Account opened =
        paper.open(
            settings.applyTo(
                new PaperRepository.Account(
                    0,
                    name,
                    source.screen(),
                    capital,
                    capital,
                    source.maxPositions(),
                    source.riskPerTrade(),
                    source.maxPosition(),
                    source.atrMultiple(),
                    source.maxHoldSessions(),
                    source.regimeFilter(),
                    source.slippageBps(),
                    r.goLiveCriteria() == null ? source.goLiveCriteria() : r.goLiveCriteria(),
                    r.startOn() == null ? paper.latestCandleDate() : r.startOn(),
                    true,
                    "ACTIVE")));
    jdbc.sql("update paper_account set cloned_from = :src where id = :id")
        .param("src", sourceId)
        .param("id", opened.id())
        .update();
    List<AccountSettings.Change> changes = AccountSettings.of(source).changesTo(settings);
    audit.record(
        by,
        "ACCOUNT_CLONED",
        "PAPER_ACCOUNT",
        opened.id(),
        opened.id(),
        AuditLog.details("from", sourceId, "changes", changes, "capital", capital));
    return opened;
  }
}
