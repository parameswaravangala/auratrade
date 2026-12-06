package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class DataFreshnessAlertsTest {
  private static final LocalDate SESSION = LocalDate.parse("2026-12-01");

  @Test
  void warnsOnceForAStaleSessionAndReportsRecovery(CapturedOutput output) {
    var freshness = mock(DataFreshnessService.class);
    when(freshness.freshness()).thenReturn(freshness(0), freshness(0), freshness(1));
    var alerts = new DataFreshnessAlerts(freshness);

    alerts.check();
    alerts.check();
    alerts.check();

    assertThat(output.getAll()).containsOnlyOnce("Market data freshness degraded");
    assertThat(output.getAll()).contains("Market data freshness recovered for 2026-12-01");
  }

  private static DataFreshnessService.Freshness freshness(int current) {
    return new DataFreshnessService.Freshness(
        Instant.parse("2026-12-01T12:00:00Z"),
        SESSION,
        "16:30",
        "TEST",
        null,
        null,
        new DataFreshnessService.Shares(1, current, Map.of(), 1 - current, List.of()),
        List.of(),
        List.of());
  }
}
