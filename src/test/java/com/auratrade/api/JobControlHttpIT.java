package com.auratrade.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.jobs.ScheduledJob;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.MOCK,
    properties = {
      "auratrade.external-fetch.enabled=false", "auratrade.jobs.enabled=false",
      "auratrade.marketdata.upstox.stream.enabled=false",
          "auratrade.news.shadow-review.enabled=false",
      "auratrade.news.feed-monitor.allowed-sources=", "spring.datasource.hikari.maximum-pool-size=2"
    })
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class JobControlHttpIT extends PostgresIntegrationTest {
  @Autowired MockMvc mvc;
  @Autowired List<ScheduledJob> jobs;
  @Autowired JdbcClient db;
  @Autowired AuditLog audit;
  private static final String PATH = "/api/v1/jobs/maintenance";
  private static final String HOST = "localhost:8080";

  @Test
  @WithMockUser(roles = "ACCOUNT_USER")
  void rejectsAccountUser() throws Exception {
    mvc.perform(get(PATH).header("Host", HOST)).andExpect(status().isForbidden());
    mvc.perform(post(PATH + "/test").header("Host", HOST).with(csrf()))
        .andExpect(status().isForbidden());
  }

  @Test
  @WithMockUser(username = "maintenance-owner", roles = "OWNER")
  void ownerCanReviewAndChangeAHoldButCannotOverrideGlobalSwitch() throws Exception {
    String name = jobs.getFirst().name();
    String path = PATH + "/" + name;
    String pause = "{\"revision\":0,\"minutes\":15,\"reason\":\"Repair test\"}";
    try {
      mvc.perform(post(path).header("Host", HOST).contentType("application/json").content(pause))
          .andExpect(status().isForbidden());
      mvc.perform(
              post(path)
                  .header("Host", HOST)
                  .with(csrf())
                  .contentType("application/json")
                  .content(pause.replace("15", "-5")))
          .andExpect(status().isBadRequest());
      mvc.perform(
              post(path)
                  .header("Host", HOST)
                  .with(csrf())
                  .contentType("application/json")
                  .content(pause))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.active").value(true))
          .andExpect(jsonPath("$.revision").value(1));
      mvc.perform(
              post(path)
                  .header("Host", HOST)
                  .with(csrf())
                  .contentType("application/json")
                  .content(pause))
          .andExpect(status().isConflict());
      mvc.perform(get(PATH).header("Host", HOST))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$[0].actor").value("maintenance-owner"));
      mvc.perform(
              post(path)
                  .header("Host", HOST)
                  .with(csrf())
                  .contentType("application/json")
                  .content("{\"revision\":1,\"minutes\":0,\"reason\":\"Restored\"}"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.active").value(false));
      mvc.perform(post("/api/v1/jobs/" + name + "/run").header("Host", HOST).with(csrf()))
          .andExpect(status().isConflict());
      assertThat(audit.recent(2, null, "maintenance-owner"))
          .extracting(AuditLog.Entry::action)
          .containsExactly("JOB_RESUMED", "JOB_PAUSED");
    } finally {
      db.sql("delete from job_maintenance where job_name=:job").param("job", name).update();
    }
  }

  private static final String CONFIG = "/api/v1/operations/configuration";

  @Test
  @WithMockUser(roles = "ACCOUNT_USER")
  void configIsOwnerOnly() throws Exception {
    mvc.perform(get(CONFIG).header("Host", HOST)).andExpect(status().isForbidden());
    mvc.perform(post(CONFIG).header("Host", HOST).with(csrf())).andExpect(status().isForbidden());
  }

  private org.springframework.test.web.servlet.ResultActions saveConfig(
      String scope, int rev, String payload) throws Exception {
    return mvc.perform(
        post(CONFIG)
            .header("Host", HOST)
            .with(csrf())
            .contentType("application/json")
            .content(
                "{\"scope\":\""
                    + scope
                    + "\",\"expectedRevision\":"
                    + rev
                    + ",\"reason\":\"Review settings\","
                    + payload
                    + "}"));
  }

  @Test
  @WithMockUser(username = "config-owner", roles = "OWNER")
  void revisionsAndRollback() throws Exception {
    mvc.perform(post(CONFIG).header("Host", HOST)).andExpect(status().isForbidden());
    String draft =
        "\"settings\":{\"minimumRuns\":25,\"historyRuns\":100,\"deviations\":3,\"feedHours\":12,\"quarantine\":1,\"pipelineMinutes\":7,\"minimumTrades\":0,\"longRunMinutes\":120,\"attentionFirst\":true}";
    saveConfig("monitoring", 1, draft.replace(":7,", ":0,")).andExpect(status().isBadRequest());
    saveConfig("monitoring", 1, draft)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.revision").value(2));
    saveConfig("monitoring", 1, draft).andExpect(status().isConflict());
    saveConfig("monitoring", 2, "\"restoreRevision\":1")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.settings.pipelineMinutes").value(60))
        .andExpect(jsonPath("$.revision").value(3));
    mvc.perform(get(CONFIG).header("Host", HOST).param("before", "3"))
        .andExpect(jsonPath("$[0].settings.pipelineMinutes").value(7));
    // This server streams no prices, so the owner's switch may turn them off but never on.
    saveConfig("live-prices", 1, "\"settings\":{\"enabled\":false,\"more\":1}")
        .andExpect(status().isBadRequest());
    saveConfig("live-prices", 1, "\"settings\":{\"enabled\":false}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.actor").value("config-owner"));
    saveConfig("live-prices", 2, "\"settings\":{\"enabled\":true}")
        .andExpect(status().isConflict());
    String feed = "\"settings\":{\"enabled\":false,\"intervalMinutes\":45}";
    saveConfig("RBI", 1, feed.replace("false", "true")).andExpect(status().isConflict());
    saveConfig("RBI", 1, feed)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.actor").value("config-owner"));
    assertThat(
            db.sql("select interval_minutes from intelligence_feed_monitor where feed_id='RBI'")
                .query(Integer.class)
                .single())
        .isEqualTo(45);
    saveConfig("RBI", 2, "\"restoreRevision\":1")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.settings.intervalMinutes").value(30));
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> db.sql("delete from workspace_config_revision where scope='RBI'").update())
        .hasStackTraceContaining("append only");
  }

  @Test
  @WithMockUser(roles = "OWNER")
  @org.springframework.transaction.annotation.Transactional
  void futureSlowRunsCannotAffectFit() throws Exception {
    db.sql(
            """
            insert into job_run(job_name,trigger_type,window_from,window_to,status,started_at,finished_at)
            select 'review-test','MANUAL',current_date,current_date,'SUCCEEDED',
            now()-i*interval '1 hour',now()-i*interval '1 hour'+case when i<=5 then interval '100 seconds' else interval '10 seconds' end
            from generate_series(1,25) i
            """)
        .update();
    mvc.perform(get("/api/v1/operations/reliability").header("Host", HOST))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$[?(@.job == 'review-test')].heldOut")
                .value(org.hamcrest.Matchers.hasItem(5)))
        .andExpect(
            jsonPath("$[?(@.job == 'review-test')].outliers")
                .value(org.hamcrest.Matchers.hasItem(5)));
  }

  @Test
  void racingOwnersAndRecovery() throws Exception {
    var owner =
        org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
            .user("race-test")
            .roles("OWNER");
    var start = new java.util.concurrent.CountDownLatch(1);
    long current =
        db.sql("select max(revision) from workspace_config_revision where scope='SEBI'")
            .query(Long.class)
            .single();
    String body =
        """
        {"scope":"SEBI","expectedRevision":%d,"reason":"Race check","settings":{"enabled":false,"intervalMinutes":90}}
        """
            .formatted(current);
    try (var pool = java.util.concurrent.Executors.newFixedThreadPool(4)) {
      List<java.util.concurrent.Future<Integer>> writes = new java.util.ArrayList<>();
      for (int i = 0; i < 4; i++) {
        writes.add(
            pool.submit(() -> {
              start.await();
              return mvc.perform(
                      post(CONFIG)
                          .with(owner)
                          .header("Host", HOST)
                          .with(csrf())
                          .contentType("application/json")
                          .content(body))
                  .andReturn()
                  .getResponse()
                  .getStatus();
            }));
      }
      start.countDown();
      List<Integer> codes = new java.util.ArrayList<>();
      for (var write : writes) codes.add(write.get(30, java.util.concurrent.TimeUnit.SECONDS));
      assertThat(codes).containsExactlyInAnyOrder(200, 409, 409, 409);
    }
    assertThat(
            db.sql(
                    "select count(*) from audit_event where actor='race-test' and action='CONFIG_PUBLISHED'")
                .query(Integer.class)
                .single())
        .isOne();
    String restore =
        """
        {"scope":"SEBI","expectedRevision":%d,"reason":"Recover baseline","restoreRevision":%d}
        """
            .formatted(current + 1, current);
    mvc.perform(
            post(CONFIG)
                .with(owner)
                .header("Host", HOST)
                .with(csrf())
                .contentType("application/json")
                .content(restore))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.restoredFrom").value((int) current));
    assertThat(
            db.sql("select interval_minutes from intelligence_feed_monitor where feed_id='SEBI'")
                .query(Integer.class)
                .single())
        .isEqualTo(30);
  }

  @Test
  @WithMockUser(roles = "OWNER")
  @org.springframework.transaction.annotation.Transactional
  void boundedRuntimeReviewAtCapacity() throws Exception {
    db.sql(
            """
            insert into job_run(job_name,trigger_type,window_from,window_to,status,started_at,finished_at)
            select 'sample-'||(i%100),'MANUAL',current_date,current_date,'SUCCEEDED',now()-i*interval '1 minute',now()-i*interval '1 minute'+interval '15 seconds'
            from generate_series(1,10000) i
            """)
        .update();
    long[] times = new long[10];
    for (int i = 0; i < times.length; i++) {
      long start = System.nanoTime();
      mvc.perform(get("/api/v1/operations/reliability").header("Host", HOST))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.length()").value(org.hamcrest.Matchers.greaterThanOrEqualTo(100)));
      times[i] = (System.nanoTime() - start) / 1000000;
    }
    java.util.Arrays.sort(times);
    org.slf4j.LoggerFactory.getLogger(JobControlHttpIT.class)
        .info(
            "Runtime review 10000 rows, 10 requests in ms (sorted) {}",
            java.util.Arrays.toString(times));
  }
}
