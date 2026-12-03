package com.auratrade.selection;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.marketdata.EodCandleJob;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.ScheduledJob.JobWindow;
import java.time.LocalDate;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DiscoveryRankingJobTest {

  // Made-up calendar: every weekday of 2026 trades. 2026-12-01 is a Tuesday.
  private static final TradingCalendar CALENDAR =
      new TradingCalendar(Set.of(), Set.of(), Set.of(2026));
  private static final LocalDate MON = LocalDate.parse("2026-11-30");
  private static final LocalDate TUE = LocalDate.parse("2026-12-01");
  private static final LocalDate WED = LocalDate.parse("2026-12-02");
  private static final LocalDate FRI_BEFORE = LocalDate.parse("2026-11-27");

  private static DiscoveryRankingJob job(Optional<LocalDate> eodDone, int maxCatchUp) {
    JobRunRepository runs =
        new JobRunRepository(null) {
          @Override
          public Optional<LocalDate> lastCompletedWindowEnd(String job) {
            assertThat(job).isEqualTo(EodCandleJob.NAME);
            return eodDone;
          }
        };
    return new DiscoveryRankingJob(null, CALENDAR, runs, maxCatchUp);
  }

  @Test
  void owesNothingBeforeTheEodJobHasCompletedASession() {
    assertThat(job(Optional.empty(), 2).plan(Optional.empty())).isEmpty();
  }

  @Test
  void firstRunRanksTheLatestSessionAndTheOneBefore() {
    assertThat(job(Optional.of(TUE), 2).plan(Optional.empty())).contains(new JobWindow(MON, TUE));
  }

  @Test
  void catchUpSkipsTheWeekendWhenCountingSessions() {
    assertThat(job(Optional.of(MON), 2).plan(Optional.empty()))
        .contains(new JobWindow(FRI_BEFORE, MON));
  }

  @Test
  void owesOnlySessionsAfterTheLastRankedOne() {
    assertThat(job(Optional.of(WED), 5).plan(Optional.of(TUE))).contains(new JobWindow(WED, WED));
  }

  @Test
  void owesNothingWhenTheLatestCompletedSessionIsRanked() {
    assertThat(job(Optional.of(TUE), 2).plan(Optional.of(TUE))).isEmpty();
  }

  @Test
  void aLongGapIsCappedToTheLatestSessions() {
    assertThat(job(Optional.of(WED), 2).plan(Optional.of(LocalDate.parse("2026-10-01"))))
        .contains(new JobWindow(TUE, WED));
  }
}
