package com.auratrade.api;

import com.auratrade.platform.news.CorrectedNews;
import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** What the database holds about one NSE share for its page. Reads only. */
@Repository
class StockResearchReader {

  record Share(long id, String symbol, String name, String isin) {}

  /** A company's own filing with an exchange. */
  record Filing(Instant at, String source, String title, String text, String link) {}

  record Rank(LocalDate session, int rank, BigDecimal score) {}

  /** Changes are fractions, up to the newest close; null without enough history. */
  record Moves(
      long instrumentId,
      LocalDate asOf,
      BigDecimal close,
      BigDecimal day,
      BigDecimal days20,
      BigDecimal days60) {}

  /** A story Omega tied to the share and what its words say. */
  record ShareStory(
      Instant at, String headline, String link, String source, String reason, String effect) {}

  record Place(int place, int rank, String headline, String source, String reason) {}

  /**
   * Omega's lists of the newest session it sent, and where this share stands on each.
   *
   * @param forecast the place in the 09:00 forecast's ten, or null
   * @param removed why the share left the list during the session, or null
   */
  record OmegaView(
      LocalDate forecastSession,
      Integer forecast,
      LocalDate listSession,
      Instant morningAt,
      Place morning,
      Instant liveAt,
      Place live,
      String removed,
      List<ShareStory> stories) {}

  private final JdbcClient jdbc;

  StockResearchReader(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  Optional<Share> share(String symbol) {
    return jdbc.sql(
            """
            select id, trading_symbol as symbol, name, isin from instrument_live
            where exchange = 'NSE' and segment = 'EQ' and trading_symbol = :symbol
              and isin is not null
            order by last_seen_on desc nulls last, (series = 'EQ') desc, id limit 1
            """)
        .param("symbol", symbol)
        .query(Share.class)
        .optional();
  }

  List<Filing> filings(long instrumentId, int limit) {
    return jdbc.sql(
            """
            select * from (
              select distinct on (d.canonical_url, d.raw_payload->>'description')
                     coalesce(d.published_at, d.source_seen_at) as at, d.source_name as source,
                     d.title, d.raw_payload->>'description' as text, d.canonical_url as link
              from market_intelligence_event e
              join market_intelligence_source_document d on d.id = e.source_document_id
              where e.instrument_id = :id
              order by d.canonical_url, d.raw_payload->>'description',
                       coalesce(d.published_at, d.source_seen_at)) f
            order by at desc limit :limit
            """)
        .param("id", instrumentId)
        .param("limit", limit)
        .query((rs, n) ->
            new Filing(
                rs.getTimestamp("at").toInstant(),
                rs.getString("source"),
                rs.getString("title"),
                rs.getString("text"),
                web(rs.getString("link"))))
        .list();
  }

  List<Rank> ranks(long instrumentId, int limit) {
    return jdbc.sql(
            """
            select r.as_of, r.score_rank, r.score from discovery_ranking r
            where r.instrument_id = :id
              and r.candle_source = (select candle_source from discovery_run
                  order by as_of desc, computed_at desc, candle_source limit 1)
            order by r.as_of desc limit :limit
            """)
        .param("id", instrumentId)
        .param("limit", limit)
        .query((rs, n) ->
            new Rank(rs.getObject(1, LocalDate.class), rs.getInt(2), rs.getBigDecimal(3)))
        .list();
  }

  /** The active shares behind provider keys such as {@code NSE_EQ|INE...}. */
  List<Share> byIsin(Collection<String> isins) {
    if (isins.isEmpty()) {
      return List.of();
    }
    return jdbc.sql(
            """
            select distinct on (isin) id, trading_symbol as symbol, name, isin from instrument_live
            where exchange = 'NSE' and segment = 'EQ' and isin in (:isins)
            order by isin, last_seen_on desc nulls last, (series = 'EQ') desc, id
            """)
        .param("isins", isins)
        .query(Share.class)
        .list();
  }

  List<Moves> moves(Collection<Long> ids, String source) {
    if (ids.isEmpty()) {
      return List.of();
    }
    return jdbc.sql(
            """
            select i.id, max(c.ts) filter (where c.n = 1) as ts,
                   max(c.close) filter (where c.n = 1) as now,
                   max(c.close) filter (where c.n = 2) as d1,
                   max(c.close) filter (where c.n = 21) as d20,
                   max(c.close) filter (where c.n = 61) as d60
            from instrument i
            cross join lateral (
              select ts, close, row_number() over (order by ts desc) as n from (
                select ts, close from candle_day
                where instrument_id = i.id and bar_interval = 'DAY' and source = :source
                order by ts desc limit 61) newest) c
            where i.id in (:ids)
            group by i.id
            """)
        .param("ids", ids)
        .param("source", source)
        .query((rs, n) -> {
          BigDecimal now = rs.getBigDecimal("now");
          return new Moves(
              rs.getLong("id"),
              rs.getTimestamp("ts").toInstant().atZone(MarketZones.IST).toLocalDate(),
              now,
              change(now, rs.getBigDecimal("d1")),
              change(now, rs.getBigDecimal("d20")),
              change(now, rs.getBigDecimal("d60")));
        })
        .list();
  }

  OmegaView omega(String symbol, int stories) {
    LocalDate forecast = newest("omega_top10_forecast");
    LocalDate morning = newest("omega_news_picks");
    LocalDate live = newest("omega_live_list");
    LocalDate list = morning == null || live != null && live.isAfter(morning) ? live : morning;
    return new OmegaView(
        forecast,
        jdbc.sql(
                """
                select p.key::int from omega_top10_forecast f, jsonb_each(f.picks) p
                where f.session = cast(:day as date) and p.value->>'symbol' = :symbol limit 1
                """)
            .param("day", forecast)
            .param("symbol", symbol)
            .query(Integer.class)
            .optional()
            .orElse(null),
        list,
        madeAt("omega_news_picks", list),
        place("omega_news_picks", list, symbol),
        madeAt("omega_live_list", list),
        place("omega_live_list", list, symbol),
        jdbc.sql(
                """
                select dropped->>:symbol from omega_live_list
                where session = cast(:day as date) and jsonb_exists(dropped, :symbol)
                order by made_at desc limit 1
                """)
            .param("symbol", symbol)
            .param("day", list)
            .query(String.class)
            .optional()
            .orElse(null),
        jdbc.sql(
                """
                select distinct on (at, headline) at, headline, link, source, reason, effect
                from omega_share_news n where symbol = :symbol and
                """
                    + CorrectedNews.NOT_CORRECTED
                    + " order by at desc, headline, made_at limit :limit")
            .param("symbol", symbol)
            .param("limit", stories)
            .query((rs, n) ->
                new ShareStory(
                    rs.getTimestamp("at").toInstant(),
                    rs.getString("headline"),
                    web(rs.getString("link")),
                    rs.getString("source"),
                    rs.getString("reason"),
                    rs.getString("effect")))
            .list());
  }

  private LocalDate newest(String table) {
    return jdbc.sql("select max(session) from " + table)
        .query((rs, n) -> rs.getObject(1, LocalDate.class))
        .list()
        .getFirst();
  }

  private Instant madeAt(String table, LocalDate day) {
    return jdbc.sql("select max(made_at) from " + table + " where session = cast(:day as date)")
        .param("day", day)
        .query((rs, n) -> {
          Timestamp at = rs.getTimestamp(1);
          return at == null ? null : at.toInstant();
        })
        .list()
        .getFirst();
  }

  /** The share's place on the newest version of a list. */
  private Place place(String table, LocalDate day, String symbol) {
    return jdbc.sql(
            """
            select p.key::int as place, (p.value->>'rank')::int as rank,
                   nullif(p.value->>'headline', 'none') as headline,
                   nullif(p.value->>'source', 'none') as source,
                   nullif(p.value->>'reason', 'none') as reason
            from (select items from %s where session = cast(:day as date) order by made_at desc limit 1) l,
                 jsonb_each(l.items) p
            where p.value->>'symbol' = :symbol limit 1
            """
                .formatted(table))
        .param("day", day)
        .param("symbol", symbol)
        .query(Place.class)
        .optional()
        .orElse(null);
  }

  private static BigDecimal change(BigDecimal now, BigDecimal then) {
    return now == null || then == null || then.signum() <= 0
        ? null
        : now.divide(then, 6, RoundingMode.HALF_UP).subtract(BigDecimal.ONE);
  }

  /** Feeds are not trusted: only a web address may become a link on the page. */
  private static String web(String link) {
    return link != null && link.matches("https?://\\S+") ? link : null;
  }
}
