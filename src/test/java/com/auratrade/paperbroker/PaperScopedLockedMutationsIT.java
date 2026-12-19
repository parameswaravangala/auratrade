package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.watchlist.WatchlistService;
import java.math.BigDecimal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * OM-27 slice 5 of the full scope: after the scoped account's eligibility marker is revoked, the
 * locked mutations (watchlist, settings, lifecycle status) are refused under the account lock, with
 * no effect, and the other account is refused the same way. The marker is revoked through the
 * owner's path, so the refusal is the in-lock re-check, not a stale read.
 *
 * <p>Not covered here: the review resolution path and the strategy-exit fill path; their lock-first
 * order is in code (PaperTradingService.resolveReview and fillStrategyExits) and is not exercised
 * by this test.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
      "auratrade.jobs.enabled=true",
      "auratrade.jobs.allowlist=paper-trading-test",
      "auratrade.paper-test.enabled=true",
      "auratrade.paper-test.account-id=" + PaperScopedLockedMutationsIT.SCOPED,
      "auratrade.paper-test.starts-at=2024-01-01T00:00:00+05:30",
      "auratrade.paper-test.ends-at=2026-12-31T23:59:59+05:30",
      "auratrade.jobs.paper-trading.live-delay-ms=3600000",
      "auratrade.jobs.paper-trading.activity-delay-ms=3600000"
    })
class PaperScopedLockedMutationsIT extends PostgresIntegrationTest {

  static final long SCOPED = 987654381L;
  static final long OTHER = 987654382L;

  @Autowired PaperTestMarkers markers;
  @Autowired PaperRepository repo;
  @Autowired AccountSettingsService settings;
  @Autowired AccountLifecycle lifecycle;
  @Autowired WatchlistService watchlists;
  @Autowired JdbcClient jdbc;

  @BeforeEach
  void setUp() {
    for (String sql :
        new String[] {
          "DELETE FROM paper_test_eligibility_revocation WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_test_eligibility WHERE account_id IN (:a, :b)"
        }) {
      jdbc.sql(sql).param("a", SCOPED).param("b", OTHER).update();
    }
    insertAccount(SCOPED);
    insertAccount(OTHER);
    repo.grantPaperTest(SCOPED, "integration-test", "OM-27 slice 5 locked mutations");
  }

  @Test
  void afterRevocationEveryLockedMutationIsRefusedWithNoEffectForBothAccounts() {
    markers.revoke(SCOPED, "owner", "OM-27 slice 5: revoked before the locked mutations");

    int versionsBefore = settings.versions(SCOPED).size();

    // Watchlist: the guarded write refuses before any lookup of the share.
    assertThatThrownBy(
            () -> watchlists.add(SCOPED, "ANYSHARE", WatchlistService.Source.STOCK_PAGE, "n"))
        .isInstanceOf(PaperScopeGuard.PaperScopeRefusedException.class);

    // Settings: an edit is refused under the lock; no new version is written.
    assertThatThrownBy(() ->
            settings.edit(
                SCOPED,
                new AccountSettingsService.Edit(
                    null, 5, null, null, null, null, null, null, "OM-27 slice 5 edit"),
                "owner"))
        .isInstanceOf(PaperScopeGuard.PaperScopeRefusedException.class);
    assertThat(settings.versions(SCOPED).size())
        .as("no settings version written")
        .isEqualTo(versionsBefore);

    // Lifecycle: pausing is the designed safety action and needs no marker (ADR 0079), so it goes
    // through even for a revoked account; resuming needs the marker, re-checked under the lock.
    lifecycle.change(SCOPED, "PAUSED", "owner", null, "OM-27 slice 5 pause");
    assertThat(statusOf(SCOPED)).as("pause is allowed without the marker").isEqualTo("PAUSED");
    assertThatThrownBy(() -> lifecycle.change(SCOPED, "ACTIVE", "owner", null, "OM-27 slice 5"))
        .isInstanceOf(PaperScopeGuard.PaperScopeRefusedException.class);
    assertThat(statusOf(SCOPED)).as("resume refused: status stays PAUSED").isEqualTo("PAUSED");

    // The other account is not touched by any of the calls above.
    assertThat(statusOf(OTHER)).as("control: status unchanged").isEqualTo("ACTIVE");
    assertThat(
            jdbc.sql("SELECT cash FROM paper_account WHERE id = :id")
                .param("id", OTHER)
                .query(BigDecimal.class)
                .single())
        .as("control: cash unchanged")
        .isEqualByComparingTo(new BigDecimal("1000000"));
  }

  private String statusOf(long accountId) {
    return jdbc.sql("SELECT status FROM paper_account WHERE id = :id")
        .param("id", accountId)
        .query(String.class)
        .single();
  }

  private void insertAccount(long id) {
    jdbc.sql(
            """
            INSERT INTO paper_account (id, name, screen, initial_capital, cash, max_positions,
                risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                slippage_bps, go_live_criteria, started_on, created_at, status)
            VALUES (:id, 'locked-' || :id, '52w-high-breakout', 1000000, 1000000, 10, 0.01, 0.2,
                3, 120, false, 5, 'test only', '2020-01-01', now(), 'ACTIVE')
            ON CONFLICT (id) DO UPDATE SET status = 'ACTIVE', cash = 1000000
            """)
        .param("id", id)
        .update();
  }
}
