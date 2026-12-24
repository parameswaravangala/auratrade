package com.auratrade.intelligence;

import com.auratrade.strategy.UniverseScope;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Captures the exact company-share membership used by a strategy run. */
final class StrategyUniverseRepository {
  record Member(long instrumentId, String symbol, String name) {}

  record Snapshot(
      UniverseScope scope, LocalDate snapshotDate, boolean available, List<Member> members) {
    Snapshot {
      members = List.copyOf(members);
    }
  }

  private final JdbcClient jdbc;

  StrategyUniverseRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  Snapshot load(UniverseScope scope, List<String> series, LocalDate session) {
    if (scope == UniverseScope.ALL_EQ) return allEquities(series, session);
    return nifty500(session);
  }

  /** Whether the only stored membership is newer than the session, so the session cannot use it. */
  boolean replacedAfter(UniverseScope scope, LocalDate session) {
    String latest =
        scope == UniverseScope.ALL_EQ
            ? "select max(last_seen_on) > :session from instrument_live where exchange = 'NSE'"
            : "select max(snapshot_date) > :session from index_constituent"
                + " where index_code = 'NIFTY500'";
    return jdbc.sql(latest).param("session", session).query(Boolean.class).optional().orElse(false);
  }

  /** The day each share was listed on NSE, for the shares NSE's own list gives one. */
  Map<Long, LocalDate> listedOn() {
    Map<Long, LocalDate> dates = new HashMap<>();
    jdbc.sql(
            """
            select i.id, l.listed_on from instrument_live i join nse_listing l on l.isin = i.isin
            where i.exchange = 'NSE' and i.segment = 'EQ'
            """)
        .query(rs -> {
          dates.put(rs.getLong(1), rs.getObject(2, LocalDate.class));
        });
    return dates;
  }

  private Snapshot allEquities(List<String> series, LocalDate session) {
    LocalDate latestMaster =
        jdbc.sql("select max(last_seen_on) from instrument_live where exchange = 'NSE'")
            .query(LocalDate.class)
            .optional()
            .orElse(null);
    if (latestMaster == null) return new Snapshot(UniverseScope.ALL_EQ, null, false, List.of());
    if (latestMaster.isAfter(session)) {
      return new Snapshot(UniverseScope.ALL_EQ, latestMaster, false, List.of());
    }
    List<Member> members =
        jdbc.sql(
                """
                select i.id, i.trading_symbol, i.name
                from instrument_live i
                where i.exchange = 'NSE' and i.segment = 'EQ' and i.isin is not null
                  and i.series in (:series) and i.isin not like 'INF%'
                  and i.last_seen_on = :snapshotDate
                order by i.id
                """)
            .param("series", series)
            .param("snapshotDate", latestMaster)
            .query((rs, n) -> new Member(rs.getLong(1), rs.getString(2), rs.getString(3)))
            .list();
    return new Snapshot(UniverseScope.ALL_EQ, latestMaster, true, members);
  }

  private Snapshot nifty500(LocalDate session) {
    record Meta(long count, LocalDate date) {}
    Meta meta =
        jdbc.sql(
                """
                select count(*), max(snapshot_date) from index_constituent
                where index_code = 'NIFTY500'
                """)
            .query((rs, n) -> new Meta(rs.getLong(1), rs.getObject(2, LocalDate.class)))
            .single();
    if (meta.count() == 0) {
      return new Snapshot(UniverseScope.NIFTY500, null, false, List.of());
    }
    if (meta.date() == null || !meta.date().equals(session)) {
      return new Snapshot(UniverseScope.NIFTY500, meta.date(), false, List.of());
    }
    List<Member> members =
        jdbc.sql(
                """
                select i.id, i.trading_symbol, i.name
                from index_constituent c
                join instrument_live i on i.isin = c.isin and i.exchange = 'NSE'
                where c.index_code = 'NIFTY500' and i.segment = 'EQ' and i.series = 'EQ'
                  and i.last_seen_on = (select max(last_seen_on) from instrument_live where exchange = 'NSE')
                order by i.id
                """)
            .query((rs, n) -> new Member(rs.getLong(1), rs.getString(2), rs.getString(3)))
            .list();
    // A constituent snapshot that cannot be mapped to active instruments is not a usable universe.
    return new Snapshot(UniverseScope.NIFTY500, meta.date(), true, members);
  }
}
