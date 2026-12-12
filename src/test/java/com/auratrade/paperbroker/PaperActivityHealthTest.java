package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.auratrade.marketdata.UpstoxMarketDataFeedClient;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.JobRunner;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

class PaperActivityHealthTest {
  private final AuditLog audit = mock(AuditLog.class);
  private final PaperRepository accounts = mock(PaperRepository.class);
  private final JobRunRepository runs = mock(JobRunRepository.class);
  private final JobRunner runner = mock(JobRunner.class);
  private final Instant now = Instant.parse("2026-12-09T03:35:00Z");

  @Test
  void distinguishesAccountEvaluationFromTheNextGlobalCheck() {
    var evaluated = Instant.parse("2026-12-08T14:45:00Z");
    var check = Instant.parse("2026-12-09T03:30:00Z");
    when(audit.latestPaperEvaluation(7, now))
        .thenReturn(
            Optional.of(
                new AuditLog.Entry(
                    9,
                    evaluated,
                    "paper-evaluation",
                    "PAPER_EVALUATED",
                    "PAPER_ACCOUNT",
                    "7",
                    7L,
                    Map.of("session", "2026-12-08"))));
    when(runner.lastTriggers())
        .thenReturn(
            Map.of(
                "paper-trading",
                new JobRunner.LastTrigger(
                    JobRunRepository.Trigger.SCHEDULE,
                    JobRunner.Result.NOTHING_DUE,
                    check,
                    "no new sessions")));

    var status = service(true).read(7);

    assertThat(status.lastEvaluationAt()).isEqualTo(evaluated);
    assertThat(status.lastEvaluationSession()).isEqualTo("2026-12-08");
    assertThat(status.schedulerStatus()).isEqualTo("SCHEDULED");
    assertThat(status.lastSchedulerTrigger()).isEqualTo(check);
    assertThat(status.nextScheduledCheck()).isEqualTo(Instant.parse("2026-12-09T14:45:00Z"));
    assertThat(status.feedStatus()).isEqualTo("UNAVAILABLE");
    assertThat(status.lastFeedTick()).isNull();
  }

  @Test
  void disabledSchedulerAndMissingEvaluationRemainExplicit() {
    var status = service(false).read(7);
    assertThat(status.schedulerStatus()).isEqualTo("DISABLED");
    assertThat(status.lastEvaluationAt()).isNull();
    assertThat(status.lastEvaluationSession()).isNull();
    assertThat(status.nextScheduledCheck()).isNull();
    assertThat(status.lastRunStatus()).isEqualTo("UNAVAILABLE");
  }

  private PaperActivityHealth service(boolean enabled) {
    var account = mock(PaperRepository.Account.class);
    when(account.status()).thenReturn("ACTIVE");
    when(account.screen()).thenReturn("52w-high-breakout");
    when(accounts.account(7)).thenReturn(Optional.of(account));
    ObjectProvider<UpstoxMarketDataFeedClient> noFeed =
        new DefaultListableBeanFactory().getBeanProvider(UpstoxMarketDataFeedClient.class);
    return new PaperActivityHealth(
        audit,
        accounts,
        runs,
        runner,
        noFeed,
        Clock.fixed(now, ZoneOffset.UTC),
        enabled,
        "0 15,45 20-23 * * *",
        "0 0 9 * * MON-FRI");
  }
}
