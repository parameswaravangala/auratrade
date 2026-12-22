package com.auratrade.news;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.auratrade.news.GlobalCollector.*;
import com.auratrade.platform.externalfetch.ExternalFetchGate;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

class GlobalCollectorTest {
  static final Policy POLICY = new Policy(Economy.WLD, Topic.MONETARY_POLICY, 12, 10);
  static final Instant SEEN = Instant.parse("2026-01-01T09:10:00Z");

  @Test
  void blockedBeforeAnyWork() {
    var db = mock(JdbcClient.class);
    var ingestion = mock(MarketIntelligenceIngestionService.class);
    var service =
        new GlobalCollector(
            new ExternalFetchGate(false), ingestion, db, java.time.Clock.systemUTC());
    assertThatThrownBy(() -> service.collect(Source.GDELT))
        .isInstanceOf(ExternalFetchGate.ExternalFetchDisabled.class);
    verifyNoInteractions(db, ingestion);
  }

  @Test
  void fixedHostAndNoGuessedPublication() throws Exception {
    assertThat(GlobalCollector.endpoint(Source.GDELT, POLICY).toString())
        .contains("api.gdeltproject.org", "MONETARY%20POLICY", "timespan=12h");
    var demo =
        """
        {"articles":[{"url":"https://news.example/a","title":"Synthetic bulletin"},{"url":"http://localhost/test","title":"unsafe"}]}
        """;
    var rows =
        GlobalCollector.parse(Source.GDELT, POLICY, demo.getBytes(StandardCharsets.UTF_8), SEEN);
    assertThat(rows).hasSize(1);
    assertThat(rows.getFirst().source().sourceAvailableAt()).isNull();
    assertThat(rows.getFirst().source().publishedAt()).isNull();
    assertThat(rows.getFirst().source().sourceSeenAt()).isEqualTo(SEEN);
  }

  @Test
  void validatesSeriesAndFailsClosedOnMalformedPayload() throws Exception {
    var demo =
        """
        [{},[{"countryiso3code":"WLD","date":"2025","indicator":{"id":"FP.CPI.TOTL.ZG"},"value":3.1}]]
        """;
    var row =
        GlobalCollector.parse(
                Source.WORLD_BANK, POLICY, demo.getBytes(StandardCharsets.UTF_8), SEEN)
            .getFirst();
    assertThat(row.source().title()).contains("2025", "3.1");
    assertThat(row.source().sourceAvailableAt()).isNull();
    for (String bad : java.util.List.of("{}", demo.replace("WLD", "USA"), "bad"))
      assertThatThrownBy(() ->
              GlobalCollector.parse(
                  Source.WORLD_BANK, POLICY, bad.getBytes(StandardCharsets.UTF_8), SEEN))
          .isInstanceOf(IOException.class);
  }
}
