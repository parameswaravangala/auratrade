package com.auratrade.intelligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assertions.assertAll;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;

/**
 * OM-27 simulation gate, refusal check. Runs against the running isolated simulation stack
 * (database 127.0.0.1:5434, read-only master 127.0.0.1:5433). Excluded from the normal build; run
 * with {@code ./mvnw -Psimulation-smoke test-compile failsafe:integration-test failsafe:verify
 * -Dit.test=FullMarketReplayRefusalIT}.
 *
 * <p>Preflight: the test first checks that the master holds no NIFTY 500 membership on or before
 * the session. If that changes, the test fails with a precondition message instead of asserting a
 * refusal that no longer applies. It never edits master data.
 *
 * <p>On authorised historical dates (2014 to 2019) the replay refuses at the point-in-time universe
 * step, before the NIFTY-index and minute-candle checks. Those checks are not reached here. The
 * success path (prepare and evaluate on real data) is not covered.
 */
@Tag("simulation-smoke")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("simulation")
class FullMarketReplayRefusalIT {

  private static final Logger log = LoggerFactory.getLogger(FullMarketReplayRefusalIT.class);

  /** A weekday session inside the 2014 to 2019 scope. */
  private static final LocalDate SESSION = LocalDate.of(2018, 6, 4);

  private static final String[] SIMULATION_TABLES = {
    "instrument", "instrument_provider_key", "regime_snapshot", "strategy_run"
  };
  private static final String[] MASTER_TABLES = {
    "instrument", "instrument_provider_key", "regime_snapshot"
  };

  @Autowired FullMarketReplay replay;
  @Autowired JdbcClient jdbc;

  @Value("${auratrade.simulation.master.url}")
  String masterUrl;

  @Value("${auratrade.simulation.master.username}")
  String masterUsername;

  @Value("${auratrade.simulation.master.password}")
  String masterPassword;

  /** Row count and an md5 over every row's text, so any change at all shows up. */
  private static String digest(JdbcClient client, String table) {
    return client
        .sql(
            "select count(*) || ':' || md5(coalesce(string_agg(t::text, E'\\n' order by t::text), '')) from "
                + table
                + " t")
        .query(String.class)
        .single();
  }

  private Map<String, String> simulationDigests() {
    var map = new LinkedHashMap<String, String>();
    for (String table : SIMULATION_TABLES) {
      map.put(table, digest(jdbc, table));
    }
    return map;
  }

  private Map<String, String> masterDigests(JdbcClient master) {
    var map = new LinkedHashMap<String, String>();
    for (String table : MASTER_TABLES) {
      map.put(table, digest(master, table));
    }
    return map;
  }

  @Test
  void refusesHistoricalSessionWithoutPointInTimeMembershipAndWritesNothing() {
    var master =
        JdbcClient.create(new DriverManagerDataSource(masterUrl, masterUsername, masterPassword));

    long membershipOnOrBefore =
        master
            .sql("select count(*) from nifty500_observation where observed_at::date <= :session")
            .param("session", SESSION)
            .query(Long.class)
            .single();
    assertThat(membershipOnOrBefore)
        .as(
            "precondition: no NIFTY 500 membership on or before %s. If this fails, the master data"
                + " changed and this refusal test no longer applies.",
            SESSION)
        .isZero();

    var simulationBefore = simulationDigests();
    var masterBefore = masterDigests(master);

    // Capture the outcome first, so the post-state is checked even when the refusal differs.
    Throwable thrown = catchThrowable(() -> replay.prepare(SESSION));

    var simulationAfter = simulationDigests();
    var masterAfter = masterDigests(master);
    log.info("OM-27 simulation digests before={} after={}", simulationBefore, simulationAfter);
    log.info("OM-27 master digests before={} after={}", masterBefore, masterAfter);

    assertAll(
        () ->
            assertThat(thrown)
                .as("refusal for %s", SESSION)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("No point-in-time NIFTY 500 membership"),
        () ->
            assertThat(simulationAfter)
                .as("simulation tables unchanged")
                .isEqualTo(simulationBefore),
        () -> assertThat(masterAfter).as("master tables unchanged").isEqualTo(masterBefore));
  }
}
