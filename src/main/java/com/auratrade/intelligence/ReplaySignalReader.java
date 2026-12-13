package com.auratrade.intelligence;

import com.auratrade.backtest.ReplayCapitalModel;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Shared point-in-time input for both independent and capital-constrained replay. */
@Component
@Profile("simulation")
final class ReplaySignalReader {
  record Observation(Instant time, BigDecimal price, long volume, String outcome) {}

  /**
   * One eligible signal as known at a cutoff. {@code firstPostEntryGap} is the earliest missing
   * minute after entry (its exit path is unknown); {@code conditionalEntry} means a minute before
   * entry was missing, so the entry is only an observed estimate and stays out of clean metrics.
   */
  record Signal(
      long id,
      long instrumentId,
      String strategy,
      String version,
      BigDecimal stop,
      BigDecimal entryCap,
      int rank,
      BigDecimal score,
      Observation entry,
      Observation exit,
      boolean unknownLineage,
      boolean coverageGap,
      Instant firstPostEntryGap,
      boolean conditionalEntry) {
    boolean postEntryGap() {
      return firstPostEntryGap != null;
    }

    /** Entry that the capital model may use as a clean, certifiable position. */
    boolean clean() {
      return entry != null && !conditionalEntry;
    }

    ReplayCapitalModel.Event event(Observation observation, boolean entry) {
      return new ReplayCapitalModel.Event(
          id,
          instrumentId,
          observation.time(),
          entry,
          observation.price(),
          stop,
          rank,
          score,
          entryCap,
          observation.volume());
    }

    /**
     * Unknown exit path after a missing minute: the position is held and uncertain from then on.
     */
    ReplayCapitalModel.Event uncertainty(Instant at) {
      return new ReplayCapitalModel.Event(
          id, instrumentId, at, false, null, stop, rank, score, entryCap, null);
    }
  }

  private final JdbcClient jdbc;

  ReplaySignalReader(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  List<Signal> at(LocalDate session, Instant cutoff) {
    return jdbc.sql(
            """
            select h.id,h.instrument_id,h.strategy_id,h.strategy_version,
                   (e.trade_plan->>'stop')::numeric as stop,
                   (e.trade_plan->>'maxEntry')::numeric as cap,r.rank_in_run,e.score,
                   entry.market_time as entry_time,entry.price as entry_price,
                   entry.volume as entry_volume,entry.outcome as entry_outcome,
                   exit.market_time as exit_time,exit.price as exit_price,
                   exit.volume as exit_volume,exit.outcome as exit_outcome,
                   exists(select 1 from replay_plan_outcome prior
                     where prior.recommendation_id=h.id and prior.market_time<=:cutoff
                       and prior.evaluated_revision is distinct from signal.publication_revision) as unknown_lineage,
                   exists(select 1 from replay_signal_coverage gap
                     where gap.recommendation_id=h.id
                       and gap.candle_time + interval '1 minute' <= :cutoff) as coverage_gap,
                   (select min(gap.candle_time + interval '1 minute') from replay_signal_coverage gap
                     where gap.recommendation_id=h.id and gap.candle_time>entry.candle_time
                       and gap.candle_time + interval '1 minute' <= :cutoff) as first_post_entry_gap,
                   exists(select 1 from replay_signal_coverage gap
                     where gap.recommendation_id=h.id and gap.candle_time<entry.candle_time
                       and gap.candle_time + interval '1 minute' <= :cutoff) as pre_entry_gap
            from replay_signal signal
            join recommendation h on h.id=signal.recommendation_id
            join recommendation_revision r on r.recommendation_id=signal.recommendation_id
              and r.revision=signal.publication_revision
            join strategy_evaluation e on e.run_id=r.run_id and e.instrument_id=h.instrument_id
            left join replay_plan_outcome entry on entry.recommendation_id=h.id
              and entry.evaluated_revision=signal.publication_revision
              and entry.stage='ENTRY' and entry.market_time<=:cutoff
            left join replay_plan_outcome exit on exit.recommendation_id=h.id
              and exit.evaluated_revision=signal.publication_revision
              and exit.stage='EXIT' and exit.market_time<=:cutoff
            where h.signal_session=:session and r.published_at<=:cutoff
            order by h.strategy_id,h.strategy_version,h.id
            """)
        .param("session", session)
        .param("cutoff", Timestamp.from(cutoff))
        .query((row, n) -> {
          // Mixed-revision evidence is excluded from attribution: neither leg is returned, so no
          // controller can open a position or certify a result from it.
          boolean unknownLineage = row.getBoolean("unknown_lineage");
          Timestamp firstGap = row.getTimestamp("first_post_entry_gap");
          Observation entry = unknownLineage ? null : observation(row, "entry");
          return new Signal(
              row.getLong("id"),
              row.getLong("instrument_id"),
              row.getString("strategy_id"),
              row.getString("strategy_version"),
              row.getBigDecimal("stop"),
              row.getBigDecimal("cap"),
              row.getInt("rank_in_run"),
              row.getBigDecimal("score"),
              entry,
              unknownLineage ? null : observation(row, "exit"),
              unknownLineage,
              row.getBoolean("coverage_gap"),
              firstGap == null ? null : firstGap.toInstant(),
              entry != null && row.getBoolean("pre_entry_gap"));
        })
        .list();
  }

  private static Observation observation(ResultSet row, String stage) throws SQLException {
    Timestamp time = row.getTimestamp(stage + "_time");
    return time == null
        ? null
        : new Observation(
            time.toInstant(),
            row.getBigDecimal(stage + "_price"),
            row.getLong(stage + "_volume"),
            row.getString(stage + "_outcome"));
  }
}
