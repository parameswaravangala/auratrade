package com.auratrade;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.paperbroker.PaperTestScope;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.ActiveProfiles;

/**
 * Observation profile (OM-27 Phase A): the application starts under the observation profile with
 * every outside switch off, and registers no scheduled task at all, so nothing runs on a timer (no
 * job, feed poll, news poll, backfill, paper session or watchlist update).
 */
@SpringBootTest
@ActiveProfiles("observation")
class ObservationProfileIT extends PostgresIntegrationTest {

  @Autowired ApplicationContext context;
  @Autowired PaperTestScope scope;

  @Test
  void theObservationProfileRegistersNoScheduledTask() {
    List<String> tasks = new ArrayList<>();
    for (ScheduledTaskHolder holder : context.getBeansOfType(ScheduledTaskHolder.class).values()) {
      for (ScheduledTask task : holder.getScheduledTasks()) {
        tasks.add(task.toString());
      }
    }
    assertThat(tasks).as("scheduled tasks under the observation profile").isEmpty();
  }

  @Test
  void thePaperTestScopeIsOffUnderObservation() {
    assertThat(scope).isEqualTo(PaperTestScope.OFF);
  }
}
