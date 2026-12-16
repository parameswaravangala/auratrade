package com.auratrade.intelligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;

/**
 * OM-27 simulation gate, refusal check. Runs against the running isolated simulation stack
 * (database 127.0.0.1:5434, read-only master 127.0.0.1:5433). Excluded from the normal build; run
 * with {@code ./mvnw verify -Psimulation-smoke -Dit.test=FullMarketReplayRefusalIT}.
 *
 * <p>On authorised historical dates (2014 to 2019) the replay refuses at the point-in-time universe
 * step, before the NIFTY-index and minute-candle checks. Those two checks are therefore not reached
 * by this test. The success path (prepare and evaluate on real data) is not covered: the master
 * holds no one-minute candles and no historical NIFTY 500 membership.
 */
@Tag("simulation-smoke")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("simulation")
class FullMarketReplayRefusalIT {

  /** A weekday session inside the 2014 to 2019 scope. */
  private static final LocalDate SESSION = LocalDate.of(2018, 6, 4);

  private static final String[] SIMULATION_TABLES = {
    "instrument", "instrument_provider_key", "regime_snapshot", "strategy_run"
  };
  private static final String[] MASTER_TABLES = {"instrument", "regime_snapshot"};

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

  private Map<String, String> masterDigests() {
    var client =
        JdbcClient.create(new DriverManagerDataSource(masterUrl, masterUsername, masterPassword));
    var map = new LinkedHashMap<String, String>();
    for (String table : MASTER_TABLES) {
      map.put(table, digest(client, table));
    }
    return map;
  }

  @Test
  void refusesHistoricalSessionWithoutPointInTimeMembershipAndWritesNothing() {
    var simulationBefore = simulationDigests();
    var masterBefore = masterDigests();

    assertThatThrownBy(() -> replay.prepare(SESSION))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("No point-in-time NIFTY 500 membership");

    assertThat(simulationDigests()).isEqualTo(simulationBefore);
    assertThat(masterDigests()).isEqualTo(masterBefore);
  }
}
