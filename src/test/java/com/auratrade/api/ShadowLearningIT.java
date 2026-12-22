package com.auratrade.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.operations.ShadowLearning;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.MOCK,
    properties = {
      "auratrade.external-fetch.enabled=false",
      "auratrade.jobs.enabled=false",
      "auratrade.marketdata.upstox.stream.enabled=false",
      "auratrade.news.shadow-review.enabled=false",
      "auratrade.news.feed-monitor.allowed-sources=",
      "spring.datasource.hikari.maximum-pool-size=2"
    })
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
class ShadowLearningIT extends PostgresIntegrationTest {
  @Autowired JdbcClient db;
  @Autowired ShadowLearning job;
  @Autowired org.springframework.test.web.servlet.MockMvc mvc;
  private static final String API = "/api/v1/operations/learning",
      HOST = "localhost:8080",
      CONFIG = "/api/v1/operations/configuration";

  @Test
  @WithMockUser(roles = "OWNER")
  void configAndFrozenTrainingSet() throws Exception {
    assertThat(job.plan(Optional.empty())).isEmpty();
    String settings =
        """
        {"scope":"learning","expectedRevision":1,"reason":"Offline test","settings":{"autoTrain":true,"cadenceDays":1,"lookbackDays":90,"minimumInstruments":1,"minimumSamples":30,"holdoutPct":20}}
        """;
    mvc.perform(
            post(CONFIG)
                .header("Host", HOST)
                .with(csrf())
                .contentType("application/json")
                .content(settings))
        .andExpect(status().isOk());
    var window = job.plan(Optional.empty()).orElseThrow();
    db.sql(
            """
            with symbol as (
            insert into instrument(exchange,trading_symbol,series,segment,instrument_type,tick_size,lot_size,first_seen_on,last_seen_on)
            values('NSE','DEMOLEARN','EQ','NSE','EQ',0.05,1,current_date-100,current_date) returning id
            ), calendar as (
            select i, (cast(:cutoff as date)-i)::timestamp at time zone 'Asia/Kolkata' ts from generate_series(0,50) i
            )
            insert into candle(instrument_id,bar_interval,ts,open,high,low,close,volume,source,ingested_at)
            select id,'DAY',ts,10,12,8,case when i%2=0 then 11 else 9 end,100,'UPSTOX',ts+case when i=50 then interval '2 days' else interval '17 hours' end from symbol cross join calendar
            """)
        .param("cutoff", window.to())
        .update();
    assertThat(job.execute(window).ok()).isOne();
    assertThat(job.execute(window).ok()).isZero();
    assertThat(job.plan(Optional.empty())).isEmpty();
    long id = db.sql("select max(id) from shadow_experiment").query(Long.class).single();
    mvc.perform(get(API).header("Host", HOST))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].result.train").value(40))
        .andExpect(jsonPath("$.items[0].result.holdout").value(9))
        .andExpect(jsonPath("$.items[0].result.state").value("LOWER_ERROR"));
    mvc.perform(get(API + "/" + id + "/observations").header("Host", HOST))
        .andExpect(jsonPath("$.length()").value(50));
    String review =
        """
        {"decision":"RETAIN","reason":"Synthetic test"}
        """;
    for (int i = 0; i < 2; i++)
      mvc.perform(
              post(API + "/" + id + "/review")
                  .header("Host", HOST)
                  .with(csrf())
                  .contentType("application/json")
                  .content(review))
          .andExpect(i == 0 ? status().isOk() : status().isConflict());
    mvc.perform(get(API).header("Host", HOST))
        .andExpect(jsonPath("$.items[0].decision").value("RETAIN"));
  }

  @Test
  @WithMockUser(roles = "OWNER")
  void largeHistoryAndStaleWrite() throws Exception {
    db.sql(
            """
            insert into workspace_config_revision(scope,revision,settings,actor,reason)
            select scope,n,settings,'test','Load fixture' from workspace_config_revision cross join generate_series(2,1001)n where scope='backtests' and revision=1
            """)
        .update();
    mvc.perform(get(CONFIG).header("Host", HOST).param("scope", "backtests").param("before", "980"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(20))
        .andExpect(jsonPath("$[0].revision").value(979));
  }

  @Test
  @WithMockUser(roles = "OWNER")
  void supportsCustomBacktestAssumptions() throws Exception {
    String request =
        """
        {"scope":"backtests","expectedRevision":1,"reason":"Simulation","settings":{"initialCapital":250000,"maxPositionPct":15,"slippageBps":8,"atrTenths":18,"maxHold":12,"riskBps":35,"maxPositions":6,"regime":false,"costs":true}}
        """;
    mvc.perform(
            post(CONFIG)
                .header("Host", HOST)
                .with(csrf())
                .contentType("application/json")
                .content(request.replace(":250000", ":0")))
        .andExpect(status().isBadRequest());
    mvc.perform(
            post(CONFIG)
                .header("Host", HOST)
                .with(csrf())
                .contentType("application/json")
                .content(request))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.settings.initialCapital").value(250000));
  }
}
