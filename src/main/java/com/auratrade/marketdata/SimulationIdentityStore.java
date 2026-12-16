package com.auratrade.marketdata;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Durable mapping from a run-local instrument to its original master identity. */
@Component
@Profile("simulation")
class SimulationIdentityStore {
  private final JdbcClient jdbc;

  SimulationIdentityStore(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  void bind(
      long localId,
      SimulationMasterData.Identity identity,
      LocalDate date,
      String source,
      Instant recordedAt) {
    int inserted =
        jdbc.sql(
                """
                insert into simulation_replay_identity
                  (simulation_instrument_id,master_instrument_id,master_symbol,master_isin,
                   session_date,candle_source,recorded_at)
                select id,:master,:symbol,:isin,:date,:source,:recorded
                from instrument_live where id=:local and exchange='SIMULATION'
                """)
            .param("local", localId)
            .param("master", identity.id())
            .param("symbol", identity.symbol())
            .param("isin", identity.isin())
            .param("date", date)
            .param("source", source)
            .param("recorded", Timestamp.from(recordedAt))
            .update();
    if (inserted != 1) throw new IllegalStateException("Simulation instrument missing");
  }
}
