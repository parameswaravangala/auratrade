package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;

/** The paper job's default schedule: after price adjustments (20:00 IST), retried until 23:45. */
class PaperTradingScheduleTest {

  private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

  @Test
  void runsAt2015ThenEveryHalfHourUntil2345AndNeverBeforeTheEveningJobs() throws Exception {
    Scheduled scheduled =
        PaperTradingConfig.Trigger_.class
            .getDeclaredMethod("paperTrading")
            .getAnnotation(Scheduled.class);
    assertThat(scheduled.zone()).isEqualTo("Asia/Kolkata");
    String cron = scheduled.cron().replaceAll("^\\$\\{[^:]+:(.*)}$", "$1");
    CronExpression expression = CronExpression.parse(cron);

    List<String> times = new ArrayList<>();
    ZonedDateTime t = LocalDateTime.of(2026, 12, 3, 0, 0).atZone(IST);
    ZonedDateTime end = t.plusDays(1);
    while ((t = expression.next(t)) != null && t.isBefore(end)) {
      times.add(t.toLocalTime().toString());
    }
    assertThat(times)
        .containsExactly("20:15", "20:45", "21:15", "21:45", "22:15", "22:45", "23:15", "23:45");
  }
}
