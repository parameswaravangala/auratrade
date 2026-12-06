package com.auratrade.news;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.auratrade.news.OfficialRssAdapter.Publisher;
import com.auratrade.platform.jobs.JobRunner;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ExchangeRssPollJobTest {
  @Test
  void distinguishesEmptySuccessfulFeedsFromFailedFeeds() throws IOException {
    var collector = mock(OfficialRssCollector.class);
    when(collector.collect(Publisher.NSE_ANNOUNCEMENTS)).thenReturn(List.of());
    when(collector.collect(Publisher.NSE_RESULTS)).thenReturn(List.of());
    when(collector.collect(Publisher.NSE_ACTIONS)).thenReturn(List.of());
    when(collector.collect(Publisher.BSE_ANNOUNCEMENTS)).thenThrow(new IOException("Fixture"));
    var job =
        new ExchangeRssPollJob(
            collector,
            mock(JobRunner.class),
            Clock.fixed(Instant.parse("2026-12-07T00:00:00Z"), ZoneOffset.UTC));

    var run = job.execute(job.plan(Optional.empty()).orElseThrow());
    assertThat(run.ok()).isEqualTo(3);
    assertThat(run.failed()).isEqualTo(1);
    assertThat(run.detail()).contains("NSE_RESULTS observed=0 new=0", "BSE_ANNOUNCEMENTS failed");
  }
}
