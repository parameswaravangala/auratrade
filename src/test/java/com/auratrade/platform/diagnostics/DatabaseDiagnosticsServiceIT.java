package com.auratrade.platform.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.news.FeedMonitoring;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Exercises the diagnostics against the same migrated PostgreSQL schema used by the application.
 */
@SpringBootTest
class DatabaseDiagnosticsServiceIT extends PostgresIntegrationTest {

  @Autowired DatabaseDiagnosticsService diagnostics;
  @Autowired FeedMonitoring feeds;
  @Autowired Flyway flyway;

  @Test
  void feedInventoryIncludesKnownSourcesWithoutRecordedActivity() {
    var inventory = feeds.inventory();
    assertThat(inventory)
        .anySatisfy(feed -> {
          assertThat(feed.id()).isEqualTo("BSE_ANNOUNCEMENTS");
          assertThat(feed.health()).isEqualTo("NEVER_RUN");
          assertThat(feed.lastSuccess()).isNull();
        });
    assertThat(inventory)
        .anySatisfy(feed -> {
          assertThat(feed.id()).isEqualTo("GDELT");
          assertThat(feed.readiness()).isEqualTo("PENDING");
          assertThat(feed.enabled()).isNull();
        });
  }

  @Test
  void reportsDatabaseMigrationsAndMarketDataCoverageWithoutRequiringMarketRows() {
    var report = diagnostics.inspect();

    assertThat(report.generatedAt()).isNotNull();
    assertThat(report.database().database()).isEqualTo("test");
    assertThat(report.database().user()).isEqualTo("test");
    assertThat(report.migrations().appliedMigrations()).isGreaterThanOrEqualTo(19);
    assertThat(report.migrations().latestVersion())
        .isEqualTo(flyway.info().current().getVersion().getVersion());
    assertThat(flyway.info().pending()).isEmpty();
    assertThat(report.candleCoverage()).isNotNull();
    assertThat(report.indexCoverage()).isNotNull();
    assertThat(report.tableCounts())
        .extracting(DatabaseDiagnosticsService.TableCount::table)
        .contains(
            "instrument",
            "candle",
            "candle_quality",
            "index_constituent",
            "market_context_observation",
            "paper_account",
            "paper_order",
            "paper_trade");
  }
}
