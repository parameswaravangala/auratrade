package com.auratrade.news;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.auratrade.news.OfficialRssAdapter.Publisher;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.externalfetch.ExternalFetchGate;
import com.auratrade.platform.externalfetch.ExternalFetchGate.ExternalFetchDisabled;
import java.time.Clock;
import java.time.YearMonth;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * With auratrade.external-fetch.enabled=false, every outside fetch is refused before any client,
 * ingestion, audit or database call (OM-27 review #11036). Mocks only: nothing reaches the network.
 */
class ExternalFetchRefusalTest {

  private static final ExternalFetchGate OFF = new ExternalFetchGate(false);
  private static final ExternalFetchGate ON = new ExternalFetchGate(true);
  private final Clock clock =
      Clock.fixed(java.time.Instant.parse("2026-12-18T12:00:00Z"), java.time.ZoneOffset.UTC);

  @Test
  void exchangeCollectionRefusesBeforeIngestion() {
    var ingestion = mock(MarketIntelligenceIngestionService.class);
    var assessments = mock(MarketIntelligenceAssessmentService.class);
    var publication = mock(IntelligencePublication.class);
    var validation = mock(SpecialistValidationDispatch.class);
    var collector =
        new OfficialRssCollector(ingestion, assessments, publication, validation, clock, OFF);

    assertThatThrownBy(() -> collector.collect(Publisher.NSE_ACTIONS))
        .isInstanceOf(ExternalFetchDisabled.class);
    verifyNoInteractions(ingestion, assessments, publication, validation);
  }

  @Test
  void manualFeedPollRefusesBeforeLeaseOrCollection() {
    var jdbc = mock(JdbcClient.class);
    var collector = mock(OfficialRssCollector.class);
    var feeds =
        new FeedMonitoring(
            jdbc, collector, mock(AuditLog.class), "NSE_ACTIONS", OFF, mock(GlobalCollector.class));

    assertThatThrownBy(() -> feeds.runNow(Publisher.NSE_ACTIONS, "owner"))
        .isInstanceOf(ExternalFetchDisabled.class);
    verifyNoInteractions(jdbc, collector);
  }

  @Test
  void scheduledFeedPollDoesNothingWhenDisabledEvenWithAllowlist() {
    var jdbc = mock(JdbcClient.class);
    var collector = mock(OfficialRssCollector.class);
    var feeds =
        new FeedMonitoring(
            jdbc, collector, mock(AuditLog.class), "NSE_ACTIONS", OFF, mock(GlobalCollector.class));

    feeds.pollDue();
    verifyNoInteractions(jdbc, collector);
  }

  @Test
  void macroReadRefusesBeforeRequest() {
    var cpi = new MospiCpiSource(clock, OFF);
    assertThatThrownBy(() -> cpi.read(YearMonth.of(2025, 1)))
        .isInstanceOf(ExternalFetchDisabled.class);
  }

  @Test
  void upstoxNewsRefusesEvenWhenNotConfigured() {
    // Without the gate this would return "not configured" with no request; the refusal comes first.
    var news = new UpstoxNewsSource(clock, "", "", OFF);
    assertThatThrownBy(news::latest).isInstanceOf(ExternalFetchDisabled.class);
  }

  @Test
  void enabledPathKeepsTheNotConfiguredAnswerWithoutARequest() throws Exception {
    // Enabled behaviour is unchanged: no token means no request, and the answer says so.
    var news = new UpstoxNewsSource(clock, "", "", ON);
    assertThat(news.latest().configured()).isFalse();
  }
}
