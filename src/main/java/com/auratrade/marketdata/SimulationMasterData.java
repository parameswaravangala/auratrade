package com.auratrade.marketdata;

import com.auratrade.context.JdbcNewsEventContextProvider;
import com.auratrade.context.JdbcPointInTimeContextRepository;
import com.auratrade.context.PointInTimeContextProvider;
import com.auratrade.platform.time.MarketZones;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.stereotype.Component;

/**
 * Dedicated read-only master connection. Never registers as the application's primary DataSource.
 */
@Component
@Profile("simulation")
public final class SimulationMasterData {
  private final JdbcClient master;

  SimulationMasterData(
      @Value("${auratrade.simulation.master.url}") String url,
      @Value("${auratrade.simulation.master.username}") String username,
      @Value("${auratrade.simulation.master.password}") String password) {
    if (!url.equals("jdbc:postgresql://127.0.0.1:5433/auratrade")
        || !username.equals("aura_simulation_reader")
        || password.isBlank()) {
      throw new IllegalStateException("Unsafe simulation master datasource configuration");
    }
    var source = new DriverManagerDataSource(url, username, password);
    var properties = new Properties();
    properties.setProperty("options", "-c default_transaction_read_only=on");
    properties.setProperty("connectTimeout", "5");
    properties.setProperty("socketTimeout", "30");
    source.setConnectionProperties(properties);
    master = JdbcClient.create(source);
    boolean safe =
        master
            .sql(
                """
                select current_database()='auratrade'
                  and current_user='aura_simulation_reader'
                  and current_setting('transaction_read_only')='on'
                  and not exists (
                    select 1 from pg_roles where rolname=current_user
                      and (rolsuper or rolcreaterole or rolcreatedb or rolreplication or rolbypassrls)
                  )
                  and not has_schema_privilege(current_user,'public','CREATE')
                  and not exists (
                    select 1 from pg_class c join pg_namespace n on n.oid=c.relnamespace
                    where n.nspname='public' and c.relkind in ('r','p','v','m','f')
                      and has_table_privilege(current_user,c.oid,
                        'INSERT,UPDATE,DELETE,TRUNCATE,REFERENCES,TRIGGER')
                  )
                """)
            .query(Boolean.class)
            .single();
    if (!safe)
      throw new IllegalStateException("Simulation master must use a read-only database role");
  }

  record Selection(
      long instrumentId,
      String symbol,
      LocalDate date,
      String source,
      int minuteBars,
      int dailyBars) {}

  Selection available(String symbol, LocalDate date) {
    return master
        .sql(
            """
            select i.id,i.trading_symbol,c.source,count(*)::int,
                   (select count(*)::int from candle d where d.instrument_id=i.id
                     and d.bar_interval='DAY' and d.source=c.source
                     and d.ts=:day)
            from instrument i join candle c on c.instrument_id=i.id
            where i.exchange='NSE' and i.series='EQ' and i.trading_symbol=:symbol
              and c.bar_interval='MINUTE_1' and c.ts>=:open and c.ts<:end
            group by i.id,i.trading_symbol,c.source
            having count(*)=375
            order by c.source,i.id
            """)
        .param("symbol", symbol)
        .param("day", Timestamp.from(date.atStartOfDay(MarketZones.IST).toInstant()))
        .param("open", Timestamp.from(date.atTime(9, 15).atZone(MarketZones.IST).toInstant()))
        .param("end", Timestamp.from(date.atTime(15, 30).atZone(MarketZones.IST).toInstant()))
        .query((rs, n) ->
            new Selection(
                rs.getLong(1), rs.getString(2), date, rs.getString(3), rs.getInt(4), rs.getInt(5)))
        .list()
        .stream()
        .filter(s -> s.source().equals("UPSTOX"))
        .findFirst()
        .orElseThrow(
            () -> new IllegalArgumentException("Complete UPSTOX session not in master data"));
  }

  public record HistoricalMember(String isin, String symbol, Long instrumentId) {}

  public record HistoricalUniverse(
      long observationId, Instant observedAt, List<HistoricalMember> members) {}

  public HistoricalUniverse universe(LocalDate date) {
    Instant open = date.atTime(9, 15).atZone(MarketZones.IST).toInstant();
    var observation =
        master
            .sql(
                """
                select id,observed_at from nifty500_observation
                where observed_at<=:open order by observed_at desc,id desc limit 1
                """)
            .param("open", Timestamp.from(open))
            .query((rs, n) ->
                new HistoricalUniverse(rs.getLong(1), rs.getTimestamp(2).toInstant(), List.of()))
            .optional()
            .orElseThrow(
                () -> new IllegalArgumentException("No point-in-time NIFTY 500 membership"));
    var members =
        master
            .sql(
                """
                select m.isin,m.trading_symbol,i.id
                from nifty500_observation_member m
                left join lateral (
                  select case when count(*)=1 then min(id) else null end as id
                  from instrument
                  where exchange='NSE' and segment='EQ' and series='EQ'
                    and isin=m.isin and first_seen_on<=:date and last_seen_on>=:date
                ) i on true
                where m.observation_id=:id order by m.isin
                """)
            .param("date", date)
            .param("id", observation.observationId())
            .query((rs, n) ->
                new HistoricalMember(rs.getString(1), rs.getString(2), rs.getObject(3, Long.class)))
            .list();
    if (members.size() != 500) {
      throw new IllegalArgumentException("Historical NIFTY 500 membership is incomplete");
    }
    return new HistoricalUniverse(
        observation.observationId(), observation.observedAt(), List.copyOf(members));
  }

  /** Resolves stable storage keys for identities already qualified by a dated archive. */
  public Map<String, Long> archivedStorageKeys(HistoricalUniverse universe) {
    var symbols =
        universe.members().stream()
            .collect(Collectors.toMap(HistoricalMember::isin, HistoricalMember::symbol));
    record Key(String isin, String symbol, long id) {}
    return master
        .sql(
            """
            select isin,trading_symbol,id from instrument
            where exchange='NSE' and segment='EQ' and isin in (:isins)
            """)
        .param("isins", symbols.keySet())
        .query((rs, n) -> new Key(rs.getString(1), rs.getString(2), rs.getLong(3)))
        .list()
        .stream()
        .filter(k -> k.symbol().equals(symbols.get(k.isin())))
        .collect(Collectors.toUnmodifiableMap(Key::isin, Key::id));
  }

  public record HistoricalBar(long instrumentId, Candle candle) {}

  public List<HistoricalBar> window(HistoricalUniverse universe, Instant start) {
    LocalDate date = start.atZone(MarketZones.IST).toLocalDate();
    Instant open = date.atTime(9, 15).atZone(MarketZones.IST).toInstant();
    if (start.isBefore(open)
        || !start.isBefore(open.plusSeconds(375 * 60L))
        || !start.equals(start.truncatedTo(java.time.temporal.ChronoUnit.MINUTES))
        || universe.observedAt().isAfter(open)) {
      throw new IllegalArgumentException("Invalid historical market window");
    }
    var ids =
        universe.members().stream()
            .map(HistoricalMember::instrumentId)
            .filter(java.util.Objects::nonNull)
            .distinct()
            .toList();
    if (ids.isEmpty()) return List.of();
    return master
        .sql(
            """
            select instrument_id,ts,open,high,low,close,volume
            from candle
            where instrument_id in (:ids) and bar_interval='MINUTE_1'
              and source='UPSTOX' and ts>=:open and ts<=:start
            order by instrument_id,ts
            """)
        .param("ids", ids)
        .param("open", Timestamp.from(open))
        .param("start", Timestamp.from(start))
        .query((rs, n) ->
            new HistoricalBar(
                rs.getLong(1),
                new Candle(
                    rs.getTimestamp(2).toInstant(),
                    rs.getBigDecimal(3),
                    rs.getBigDecimal(4),
                    rs.getBigDecimal(5),
                    rs.getBigDecimal(6),
                    rs.getLong(7))))
        .list();
  }

  public record HistoricalRegime(
      long id, LocalDate session, Instant computedAt, String state, boolean complete) {}

  public java.util.Optional<HistoricalRegime> priorRegime(LocalDate session, Instant asOf) {
    return master
        .sql(
            """
            select s.id,s.session_date,s.computed_at,s.state,s.complete
            from regime_snapshot s join instrument i on i.id=s.index_instrument_id
            where s.methodology_id='nifty-trend' and s.methodology_version='1.0.0'
              and s.session_date=:session and s.computed_at<=:asOf
              and i.exchange='NSE' and i.trading_symbol='NIFTY'
              and s.candle_source='UPSTOX'
            order by s.read_seq desc limit 1
            """)
        .param("session", session)
        .param("asOf", Timestamp.from(asOf))
        .query((rs, n) ->
            new HistoricalRegime(
                rs.getLong(1),
                rs.getObject(2, LocalDate.class),
                rs.getTimestamp(3).toInstant(),
                rs.getString(4),
                rs.getBoolean(5)))
        .optional();
  }

  /** Current stored versions only, restricted to bars ingested before the replay boundary. */
  public CandleSeriesReader.IndexHistory knownIndexHistory(
      LocalDate from, LocalDate to, Instant asOf) {
    long id =
        master
            .sql(
                """
                select id from instrument
                where exchange='NSE' and segment='INDEX' and trading_symbol='NIFTY'
                """)
            .query(Long.class)
            .single();
    var bars =
        master
            .sql(
                """
                select ts,open,high,low,close,volume,ingested_at
                from candle
                where instrument_id=:id and source='UPSTOX' and bar_interval='DAY'
                  and ts>=:from and ts<:until and ingested_at<=:asOf
                order by ts
                """)
            .param("id", id)
            .param("from", Timestamp.from(from.atStartOfDay(MarketZones.IST).toInstant()))
            .param(
                "until", Timestamp.from(to.plusDays(1).atStartOfDay(MarketZones.IST).toInstant()))
            .param("asOf", Timestamp.from(asOf))
            .query((rs, n) ->
                new CandleSeriesReader.RegimeBar(
                    new Candle(
                        rs.getTimestamp(1).toInstant(),
                        rs.getBigDecimal(2),
                        rs.getBigDecimal(3),
                        rs.getBigDecimal(4),
                        rs.getBigDecimal(5),
                        rs.getLong(6)),
                    rs.getTimestamp(7).toInstant()))
            .list();
    var first =
        master
            .sql(
                """
                select min((ts at time zone 'Asia/Kolkata')::date)
                from candle where instrument_id=:id and source='UPSTOX'
                  and bar_interval='DAY' and ts<:until
                """)
            .param("id", id)
            .param(
                "until", Timestamp.from(to.plusDays(1).atStartOfDay(MarketZones.IST).toInstant()))
            .query(LocalDate.class)
            .optional()
            .orElse(null);
    return new CandleSeriesReader.IndexHistory(id, "INDEX", "NIFTY", first, bars);
  }

  public record RegimeEvidence(
      long id,
      String methodology,
      String version,
      String symbol,
      String candleSource,
      String adjustment,
      LocalDate session,
      String state,
      String unknownReason,
      boolean complete,
      int barsUsed,
      LocalDate dataAsOf,
      List<LocalDate> missingSessions,
      long readSeq,
      Instant maxBarIngestedAt,
      String inputHash,
      Instant computedAt,
      String featuresJson) {}

  public RegimeEvidence regimeEvidence(long id) {
    return master
        .sql(
            """
            select s.id,s.methodology_id,s.methodology_version,i.trading_symbol,
                   s.candle_source,s.adjustment,s.session_date,s.state,s.unknown_reason,
                   s.complete,s.bars_used,s.data_as_of,s.missing_sessions,s.read_seq,
                   s.max_bar_ingested_at,s.input_hash,s.computed_at,s.features::text
            from regime_snapshot s join instrument i on i.id=s.index_instrument_id
            where s.id=:id
            """)
        .param("id", id)
        .query((rs, n) -> {
          var missing = new java.util.ArrayList<LocalDate>();
          var array = rs.getArray(13);
          if (array != null) {
            try {
              for (Object value : (Object[]) array.getArray()) {
                missing.add(LocalDate.parse(value.toString()));
              }
            } finally {
              array.free();
            }
          }
          Timestamp ingested = rs.getTimestamp(15);
          return new RegimeEvidence(
              rs.getLong(1),
              rs.getString(2),
              rs.getString(3),
              rs.getString(4),
              rs.getString(5),
              rs.getString(6),
              rs.getObject(7, LocalDate.class),
              rs.getString(8),
              rs.getString(9),
              rs.getBoolean(10),
              rs.getInt(11),
              rs.getObject(12, LocalDate.class),
              List.copyOf(missing),
              rs.getLong(14),
              ingested == null ? null : ingested.toInstant(),
              rs.getString(16),
              rs.getTimestamp(17).toInstant(),
              rs.getString(18));
        })
        .optional()
        .orElseThrow(() -> new IllegalArgumentException("Master regime evidence unavailable"));
  }

  /** Read only the current stored EOD versions already ingested at the decision boundary. */
  public List<Candle> knownEquityHistory(
      long instrumentId, LocalDate from, LocalDate through, Instant asOf) {
    return master
        .sql(
            """
            select c.ts,c.open,c.high,c.low,c.close,c.volume
            from candle c join instrument i on i.id=c.instrument_id
            where i.exchange='NSE' and i.segment='EQ' and i.series='EQ'
              and c.instrument_id=:id and c.source='UPSTOX' and c.bar_interval='DAY'
              and c.ts>=:from and c.ts<:until and c.ingested_at<=:asOf
            order by c.ts
            """)
        .param("id", instrumentId)
        .param("from", Timestamp.from(from.atStartOfDay(MarketZones.IST).toInstant()))
        .param(
            "until", Timestamp.from(through.plusDays(1).atStartOfDay(MarketZones.IST).toInstant()))
        .param("asOf", Timestamp.from(asOf))
        .query((rs, n) ->
            new Candle(
                rs.getTimestamp(1).toInstant(),
                rs.getBigDecimal(2),
                rs.getBigDecimal(3),
                rs.getBigDecimal(4),
                rs.getBigDecimal(5),
                rs.getLong(6)))
        .list();
  }

  public record AdjustmentObservation(
      long id,
      LocalDate exDate,
      java.math.BigDecimal factor,
      String status,
      Instant observedAt,
      boolean removed) {}

  public List<AdjustmentObservation> knownAdjustments(long instrumentId, Instant asOf) {
    return master
        .sql(
            """
            select distinct on (ex_date) id,ex_date,factor,status,observed_at,removed
            from price_adjustment_observation
            where instrument_id=:id and candle_source='UPSTOX'
              and observed_at<=:asOf and ex_date<=:date
            order by ex_date,observed_at desc,id desc
            """)
        .param("id", instrumentId)
        .param("asOf", Timestamp.from(asOf))
        .param("date", asOf.atZone(MarketZones.IST).toLocalDate())
        .query((rs, n) ->
            new AdjustmentObservation(
                rs.getLong(1),
                rs.getObject(2, LocalDate.class),
                rs.getBigDecimal(3),
                rs.getString(4),
                rs.getTimestamp(5).toInstant(),
                rs.getBoolean(6)))
        .list();
  }

  public List<PriceAdjustments.Factor> adjustmentFactors(long instrumentId, Instant asOf) {
    return master
        .sql(
            """
            select ex_date,factor from (
              select distinct on (ex_date) ex_date,factor,status,removed
              from price_adjustment_observation
              where instrument_id=:id and candle_source='UPSTOX'
                and observed_at<=:asOf and ex_date<=:date
              order by ex_date,observed_at desc,id desc
            ) known where status='ACTIVE' and not removed and factor is not null
            order by ex_date
            """)
        .param("id", instrumentId)
        .param("asOf", Timestamp.from(asOf))
        .param("date", asOf.atZone(MarketZones.IST).toLocalDate())
        .query((rs, n) ->
            new PriceAdjustments.Factor(rs.getObject(1, LocalDate.class), rs.getBigDecimal(2)))
        .list();
  }

  public List<RecordedMarketReactionReader.PairedClose> reactionSamples(
      String isin, Instant from, Instant decisionAt, String source) {
    return RecordedMarketReactionReader.read(master, isin, from, decisionAt, source);
  }

  public List<PointInTimeContextProvider.Evidence> newsAt(String subject, Instant asOf) {
    var provider = new JdbcNewsEventContextProvider(new JdbcPointInTimeContextRepository(master));
    return provider.asOf(subject, asOf).evidence().stream()
        .filter(e -> e.ingestedAt() != null && !e.ingestedAt().isAfter(asOf))
        .filter(e -> e.publishedAt() == null || !e.publishedAt().isAfter(asOf))
        .filter(e -> e.eventAt() == null || !e.eventAt().isAfter(asOf))
        .toList();
  }

  record Identity(long id, String symbol, String isin) {}

  Identity identity(long instrumentId) {
    return master
        .sql(
            """
            select id,trading_symbol,isin from instrument
            where id=:id and exchange='NSE' and series='EQ' and isin is not null
            """)
        .param("id", instrumentId)
        .query((rs, n) -> new Identity(rs.getLong(1), rs.getString(2), rs.getString(3)))
        .optional()
        .orElseThrow(() -> new IllegalArgumentException("Master instrument identity unavailable"));
  }

  List<Candle> minutes(long instrumentId, LocalDate date, String source) {
    return master
        .sql(
            """
            select c.ts,c.open,c.high,c.low,c.close,c.volume
            from candle c join instrument i on i.id=c.instrument_id
            where i.exchange='NSE' and c.instrument_id=:id
              and c.bar_interval='MINUTE_1' and c.source=:source
              and c.ts>=:open and c.ts<:end
            order by c.ts
            """)
        .param("id", instrumentId)
        .param("source", source)
        .param("open", Timestamp.from(date.atTime(9, 15).atZone(MarketZones.IST).toInstant()))
        .param("end", Timestamp.from(date.atTime(15, 30).atZone(MarketZones.IST).toInstant()))
        .query((rs, n) ->
            new Candle(
                rs.getTimestamp(1).toInstant(),
                rs.getBigDecimal(2),
                rs.getBigDecimal(3),
                rs.getBigDecimal(4),
                rs.getBigDecimal(5),
                rs.getLong(6)))
        .list();
  }
}
