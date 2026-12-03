package com.auratrade.platform.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Exercises the diagnostics against the same migrated PostgreSQL schema used by the application.
 */
@SpringBootTest
class DatabaseDiagnosticsServiceIT extends PostgresIntegrationTest {

  @Autowired DatabaseDiagnosticsService diagnostics;

  @Test
  void reportsDatabaseMigrationsAndMarketDataCoverageWithoutRequiringMarketRows() {
    var report = diagnostics.inspect();

    assertThat(report.generatedAt()).isNotNull();
    assertThat(report.database().database()).isEqualTo("test");
    assertThat(report.database().user()).isEqualTo("test");
    assertThat(report.migrations().appliedMigrations()).isGreaterThanOrEqualTo(19);
    assertThat(report.migrations().latestVersion()).isEqualTo("32");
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
