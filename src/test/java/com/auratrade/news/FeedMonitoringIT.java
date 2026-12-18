package com.auratrade.news;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.news.OfficialRssAdapter.Publisher;
import java.io.IOException;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    // The collector is mocked, so no outside fetch happens; the gate is on only so runNow proceeds.
    properties = {
      "auratrade.news.feed-monitor.allowed-sources=RBI",
      "auratrade.external-fetch.enabled=true"
    })
@Transactional
class FeedMonitoringIT extends PostgresIntegrationTest {
  @Autowired FeedMonitoring feeds;
  @Autowired JdbcClient jdbc;
  @MockitoBean OfficialRssCollector collector;

  @Test
  void keepsUnconfiguredFeedsDisabledAndAuditsPauseAndResume() {
    assertThatThrownBy(() -> feeds.configure(Publisher.PIB, true, 30, "feed-operator"))
        .isInstanceOf(IllegalStateException.class);
    assertThat(feeds.configure(Publisher.RBI, true, 45, "feed-operator").enabled()).isTrue();
    assertThat(feeds.configure(Publisher.RBI, false, 45, "feed-operator").enabled()).isFalse();
    assertThat(feeds.configure(Publisher.RBI, true, 45, "feed-operator").intervalMinutes())
        .isEqualTo(45);
    feeds.configure(Publisher.RBI, true, 45, "feed-operator");

    assertThat(
            jdbc.sql(
                    """
                    select count(*) from audit_event
                    where actor = 'feed-operator' and action = 'INTELLIGENCE_FEED_CONFIGURED'
                    """)
                .query(Long.class)
                .single())
        .isEqualTo(3);
  }

  @Test
  void recordsRetryAfterAndRejectsAnotherPollDuringTheBackoff() throws IOException {
    var retryAt = OffsetDateTime.now().plusMinutes(5);
    when(collector.collect(Publisher.RBI)).thenThrow(new OfficialRssCollector.RateLimited(retryAt));

    var outcome = feeds.runNow(Publisher.RBI, "feed-operator");
    assertThat(outcome.health()).isEqualTo("RATE_LIMITED");
    assertThat(outcome.retryAt().toInstant())
        .isCloseTo(
            retryAt.toInstant(),
            org.assertj.core.api.Assertions.within(1, java.time.temporal.ChronoUnit.MILLIS));
    assertThatThrownBy(() -> feeds.runNow(Publisher.RBI, "feed-operator"))
        .isInstanceOf(IllegalStateException.class);
    verify(collector, times(1)).collect(Publisher.RBI);
  }
}
