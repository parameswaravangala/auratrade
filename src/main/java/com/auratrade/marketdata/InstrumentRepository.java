package com.auratrade.marketdata;

import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Plain JDBC access to the instrument master (ADR 0013, 0015). Securities are identified by
 * (exchange, isin), indices by (exchange, segment, trading_symbol). Provider keys are kept in
 * instrument_provider_key.
 */
public class InstrumentRepository {

  private final JdbcClient jdbc;
  private final NamedParameterJdbcTemplate batch;

  InstrumentRepository(JdbcClient jdbc, NamedParameterJdbcTemplate batch) {
    this.jdbc = jdbc;
    this.batch = batch;
  }

  /** Identity (see {@link InstrumentLoader#identity}) to current symbol, active or not. */
  Map<String, String> symbolsByIdentity(String exchange) {
    Map<String, String> out = new HashMap<>();
    jdbc.sql(
            """
            select case when isin is not null then 'ISIN|' || isin
                        else 'INDEX|' || trading_symbol end,
                   trading_symbol
            from instrument_live
            where exchange = :exchange and identity_scope = 'LIVE_MASTER'
              and (isin is not null or segment = 'INDEX')
            """)
        .param("exchange", exchange)
        .query(rs -> {
          out.put(rs.getString(1), rs.getString(2));
        });
    return out;
  }

  /** The most recent load date before {@code date}, if any. */
  Optional<LocalDate> lastLoadBefore(String exchange, LocalDate date) {
    return jdbc.sql(
            "select max(last_seen_on) from instrument_live where exchange = :exchange"
                + " and last_seen_on < :date")
        .param("exchange", exchange)
        .param("date", date)
        .query(LocalDate.class)
        .optional();
  }

  int countSeenOn(String exchange, LocalDate date) {
    return jdbc.sql(
            "select count(*) from instrument_live where exchange = :exchange and last_seen_on = :date")
        .param("exchange", exchange)
        .param("date", date)
        .query(Integer.class)
        .single();
  }

  /**
   * The ISINs among {@code isins} that exist only as HISTORICAL_ONLY identities on {@code
   * exchange}.
   */
  Set<String> historicalIsins(String exchange, Set<String> isins) {
    if (isins.isEmpty()) {
      return Set.of();
    }
    return Set.copyOf(
        jdbc.sql(
                """
                select isin from instrument
                where exchange = :exchange and identity_scope = 'HISTORICAL_ONLY' and isin in (:isins)
                """)
            .param("exchange", exchange)
            .param("isins", isins)
            .query(String.class)
            .list());
  }

  /**
   * Explicit promotion of one HISTORICAL_ONLY identity to the live master, in the caller's
   * transaction. The same row and id are kept; only master metadata and scope change, and the
   * identity key (exchange, isin) is never touched. Fails closed unless exactly one historical row
   * matches. The promotion flag is transaction-local and cleared straight after the update.
   */
  void promoteHistorical(Instrument i, String provider, LocalDate seenOn) {
    SqlParameterSource row = params(List.of(i), false, provider, seenOn)[0];
    jdbc.sql("select set_config('auratrade.promote_instrument', 'on', true)").query().singleRow();
    int updated =
        batch.update(
            """
            update instrument
            set identity_scope = 'LIVE_MASTER', segment = :segment, trading_symbol = :symbol,
                series = :series, instrument_type = :series, name = :name,
                exchange_token = :exchangeToken, tick_size = :tick, lot_size = :lot,
                first_seen_on = :seen, last_seen_on = :seen
            where exchange = :exchange and isin = :isin and identity_scope = 'HISTORICAL_ONLY'
            """,
            row);
    jdbc.sql("select set_config('auratrade.promote_instrument', 'off', true)").query().singleRow();
    if (updated != 1) {
      throw new IllegalStateException(
          "promotion matched " + updated + " historical rows; refused (fail closed)");
    }
  }

  /**
   * Inserts new instruments and refreshes existing ones (first_seen_on never changes), then records
   * each instrument's key at {@code provider}.
   */
  void upsertAll(List<Instrument> instruments, String provider, LocalDate seenOn) {
    SqlParameterSource[] securities = params(instruments, false, provider, seenOn);
    SqlParameterSource[] indices = params(instruments, true, provider, seenOn);

    batch.batchUpdate(
        """
        insert into instrument (exchange, segment, trading_symbol, series, instrument_type, name,
                                isin, exchange_token, tick_size, lot_size, first_seen_on,
                                last_seen_on)
        values (:exchange, :segment, :symbol, :series, :series, :name, :isin, :exchangeToken,
                :tick, :lot, :seen, :seen)
        on conflict (exchange, isin) where isin is not null do update set
          segment = excluded.segment,
          trading_symbol = excluded.trading_symbol,
          series = excluded.series,
          instrument_type = excluded.instrument_type,
          name = excluded.name,
          exchange_token = excluded.exchange_token,
          tick_size = excluded.tick_size,
          lot_size = excluded.lot_size,
          last_seen_on = greatest(instrument.last_seen_on, excluded.last_seen_on)
        """,
        securities);
    batch.batchUpdate(
        """
        insert into instrument (exchange, segment, trading_symbol, series, instrument_type, name,
                                isin, exchange_token, tick_size, lot_size, first_seen_on,
                                last_seen_on)
        values (:exchange, :segment, :symbol, :series, :series, :name, null, :exchangeToken,
                :tick, :lot, :seen, :seen)
        on conflict (exchange, segment, trading_symbol) where isin is null do update set
          series = excluded.series,
          instrument_type = excluded.instrument_type,
          name = excluded.name,
          exchange_token = excluded.exchange_token,
          tick_size = excluded.tick_size,
          lot_size = excluded.lot_size,
          last_seen_on = greatest(instrument.last_seen_on, excluded.last_seen_on)
        """,
        indices);

    SqlParameterSource[] all = params(instruments, null, provider, seenOn);
    batch.batchUpdate(
        """
        insert into instrument_provider_key (provider, provider_key, instrument_id,
                                             first_seen_on, last_seen_on)
        select :provider, :providerKey, i.id, :seen, :seen
        from instrument_live i
        where i.exchange = :exchange and i.identity_scope = 'LIVE_MASTER'
          and (i.isin = cast(:isin as text)
               or (cast(:isin as text) is null and i.isin is null
                   and i.segment = :segment and i.trading_symbol = :symbol))
        on conflict (provider, provider_key) do update set
          instrument_id = excluded.instrument_id,
          last_seen_on = greatest(instrument_provider_key.last_seen_on, excluded.last_seen_on)
        """,
        all);
  }

  /**
   * @param indices true for indices only, false for securities only, null for all
   */
  private static SqlParameterSource[] params(
      List<Instrument> instruments, Boolean indices, String provider, LocalDate seenOn) {
    return instruments.stream()
        .filter(i -> indices == null || i.isIndex() == indices)
        .map(i ->
            new MapSqlParameterSource()
                .addValue("exchange", i.exchange())
                .addValue("segment", i.segment())
                .addValue("symbol", i.tradingSymbol())
                .addValue("series", i.series())
                .addValue("name", i.name())
                .addValue("isin", i.isin())
                .addValue("exchangeToken", i.exchangeToken())
                .addValue("tick", i.tickSize())
                .addValue("lot", i.lotSize())
                .addValue("provider", provider)
                .addValue("providerKey", i.providerKey())
                .addValue("seen", seenOn))
        .toArray(SqlParameterSource[]::new);
  }

  /** Replaces the current NIFTY 500 membership snapshot; caller supplies transaction boundary. */
  void replaceNifty500Constituents(
      List<Nifty500ConstituentFeed.Constituent> constituents,
      LocalDate sourceAsOf,
      Instant loadedAt,
      URI sourceUrl) {
    long observationId =
        jdbc.sql(
                """
                insert into nifty500_observation (observed_at, source_url)
                values (:observedAt, :sourceUrl)
                returning id
                """)
            .param("observedAt", OffsetDateTime.ofInstant(loadedAt, ZoneOffset.UTC))
            .param("sourceUrl", sourceUrl.toString())
            .query(Long.class)
            .single();
    jdbc.sql("delete from index_constituent where index_code = 'NIFTY500'").update();
    SqlParameterSource[] rows =
        constituents.stream()
            .map(c ->
                new MapSqlParameterSource()
                    .addValue("indexCode", "NIFTY500")
                    .addValue("isin", c.isin())
                    .addValue("symbol", c.symbol())
                    .addValue("company", c.companyName())
                    .addValue("industry", c.industry(), java.sql.Types.VARCHAR)
                    .addValue("observationId", observationId)
                    .addValue("snapshotDate", sourceAsOf)
                    .addValue(
                        "loadedAt",
                        OffsetDateTime.ofInstant(loadedAt, ZoneOffset.UTC),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE))
            .toArray(SqlParameterSource[]::new);
    batch.batchUpdate(
        """
        insert into index_constituent
          (index_code, isin, trading_symbol, company_name, snapshot_date, loaded_at)
        values (:indexCode, :isin, :symbol, :company, :snapshotDate, :loadedAt)
        """,
        rows);
    batch.batchUpdate(
        """
        insert into nifty500_observation_member
          (observation_id, isin, trading_symbol, company_name, industry)
        values (:observationId, :isin, :symbol, :company, :industry)
        """,
        rows);
  }

  public record Nifty500CompanyObservation(
      String isin,
      String symbol,
      String companyName,
      String industry,
      Instant observedAt,
      String sourceUrl) {}

  /** Searches the latest complete snapshot observed by the decision time. */
  public Optional<Nifty500CompanyObservation> nifty500CompanyAsOf(String isin, Instant decisionAt) {
    return jdbc.sql(
            """
            select m.isin, m.trading_symbol, m.company_name, m.industry, o.observed_at, o.source_url
            from (
              select id, observed_at, source_url from nifty500_observation
              where observed_at <= :decisionAt order by observed_at desc, id desc limit 1
            ) o
            join nifty500_observation_member m on m.observation_id = o.id
            where m.isin = :isin
            """)
        .param("decisionAt", OffsetDateTime.ofInstant(decisionAt, ZoneOffset.UTC))
        .param("isin", isin)
        .query((rs, row) ->
            new Nifty500CompanyObservation(
                rs.getString("isin"),
                rs.getString("trading_symbol"),
                rs.getString("company_name"),
                rs.getString("industry"),
                rs.getObject("observed_at", OffsetDateTime.class).toInstant(),
                rs.getString("source_url")))
        .optional();
  }

  /** Current NIFTY 500 members mapped to active NSE cash EQ instruments with Upstox keys. */
  public Map<String, Long> nifty500UpstoxSubscriptions() {
    Map<String, Long> out = new HashMap<>();
    jdbc.sql(
            """
            select p.provider_key, i.id
            from index_constituent c
            join instrument_live i on i.isin = c.isin and i.exchange = 'NSE'
            join instrument_provider_key p
              on p.instrument_id = i.id and p.provider = 'UPSTOX'
            where c.index_code = 'NIFTY500'
              and i.segment = 'EQ'
              and i.series = 'EQ'
              and i.last_seen_on = (
                select max(last_seen_on) from instrument_live where exchange = 'NSE'
              )
            order by c.trading_symbol
            """)
        .query((rs, row) -> out.put(rs.getString(1), rs.getLong(2)))
        .list();
    return Map.copyOf(out);
  }

  /**
   * What the screens show beyond the NIFTY 500: the headline indices, Omega's latest picks, every
   * watchlist and every open paper position, in whatever series NSE trades the share now (a held
   * share can move from EQ to BE). A NIFTY 500 share whose ISIN changed (a split) is found by its
   * symbol until NSE's list carries the new one.
   */
  public Map<String, Long> displayedUpstoxSubscriptions() {
    Map<String, Long> out = new HashMap<>();
    jdbc.sql(
            """
            with wanted as (
              select symbol from (values ('NIFTY'), ('BANKNIFTY'), ('INDIA VIX')) v(symbol)
              union select symbol from watchlist_item
              union select symbol from paper_position
              union select c.trading_symbol from index_constituent c
                where c.index_code = 'NIFTY500'
              union select p.value ->> 'symbol' from jsonb_each(coalesce(
                (select picks from omega_top10_forecast order by session desc limit 1), '{}')) p
            )
            select p.provider_key, i.id
            from wanted w
            join instrument_live i
              on translate(i.trading_symbol, '& ', '__') = translate(w.symbol, '& ', '__')
            join instrument_provider_key p on p.instrument_id = i.id and p.provider = 'UPSTOX'
            where i.exchange = 'NSE'
              and i.identity_scope = 'LIVE_MASTER'
              and (i.segment = 'INDEX'
                or i.segment = 'EQ' and i.series in ('EQ', 'BE', 'SM', 'ST', 'BZ'))
              and i.last_seen_on = (
                select max(last_seen_on) from instrument_live where exchange = 'NSE')
              and p.last_seen_on = (
                select max(k.last_seen_on) from instrument_provider_key k
                where k.instrument_id = i.id and k.provider = 'UPSTOX')
            """)
        .query((rs, row) -> out.put(rs.getString(1), rs.getLong(2)))
        .list();
    return Map.copyOf(out);
  }

  /** Index codes (for example NIFTY500) whose current snapshot lists this instrument, by ISIN. */
  public List<String> indexMemberships(long instrumentId) {
    return jdbc.sql(
            """
            select c.index_code from index_constituent c
            join instrument_live i on i.isin = c.isin
            where i.id = :id
            order by c.index_code
            """)
        .param("id", instrumentId)
        .query(String.class)
        .list();
  }

  public int nifty500ConstituentCount() {
    return jdbc.sql("select count(*) from index_constituent where index_code = 'NIFTY500'")
        .query(Integer.class)
        .single();
  }

  public record Nifty500MappingCounts(long constituents, long mapped) {}

  public Nifty500MappingCounts nifty500MappingCounts() {
    return jdbc.sql(
            """
            select count(*) as constituents,
                   count(p.instrument_id) as mapped
            from index_constituent c
            left join instrument_live i
              on i.isin = c.isin and i.exchange = 'NSE' and i.segment = 'EQ'
                 and i.series = 'EQ'
            left join instrument_provider_key p
              on p.instrument_id = i.id and p.provider = 'UPSTOX'
            where c.index_code = 'NIFTY500'
            """)
        .query((rs, row) ->
            new Nifty500MappingCounts(rs.getLong("constituents"), rs.getLong("mapped")))
        .single();
  }

  /** Instrument counts per series, split into active (seen on the latest load) and inactive. */
  public List<SeriesCount> seriesCounts(String exchange) {
    return jdbc.sql(
            """
            select series,
                   count(*) filter (where last_seen_on = latest.d) as active,
                   count(*) filter (where last_seen_on < latest.d) as inactive
            from instrument_live,
                 (select max(last_seen_on) as d from instrument_live
                   where exchange = :exchange and identity_scope = 'LIVE_MASTER') latest
            where exchange = :exchange and identity_scope = 'LIVE_MASTER'
            group by series
            order by active desc, series
            """)
        .param("exchange", exchange)
        .query(SeriesCount.class)
        .list();
  }

  public record SeriesCount(String series, long active, long inactive) {}
}
