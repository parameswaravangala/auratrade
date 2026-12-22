package com.auratrade.omegabridge;

import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.paperbroker.CorporateActionGuard;
import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Reads what AuraTrade knew at the time of sending, as Omega observations: prices and candles,
 * traded value with the stated spread, news and events that carry a number, and data quality.
 *
 * <p>Point in time: {@code available_at} is when AuraTrade stored the fact, never earlier. A bar
 * restated within {@link #CORRECTION_BARS} sessions goes out again with the next revision number.
 * News text is never sent. AuraTrade computes no sentiment, so a news item without a stored number
 * is left out rather than guessed.
 */
final class OmegaObservations {

  static final int CORRECTION_BARS = 5;
  private static final int VALUE_BARS = 20;

  private record Bar(
      LocalDate date,
      BigDecimal open,
      BigDecimal high,
      BigDecimal low,
      BigDecimal close,
      long volume,
      Instant ingestedAt) {}

  private record Sent(int revision, String sha) {}

  /** What was sent before for the keys at hand, and what this message adds. One read, one write. */
  private final class Ledger {
    private final Map<String, Sent> known = new TreeMap<>();
    private final Map<String, Sent> changed = new TreeMap<>();

    Ledger(List<String> keys) {
      if (!keys.isEmpty()) {
        jdbc.sql(
                "select observation_key, revision, value_sha256 from omega_link_observed"
                    + " where observation_key in (:keys)")
            .param("keys", keys)
            .query((rs, n) -> known.put(rs.getString(1), new Sent(rs.getInt(2), rs.getString(3))))
            .list();
      }
    }

    Optional<Sent> sent(String key) {
      return Optional.ofNullable(changed.getOrDefault(key, known.get(key)));
    }

    void remember(String key, int revision, String sha) {
      Sent now = new Sent(revision, sha);
      if (!now.equals(known.get(key))) {
        changed.put(key, now);
      }
    }

    void save() {
      if (changed.isEmpty()) {
        return;
      }
      Map<String, Object> rows = new TreeMap<>();
      changed.forEach(
          (k, s) -> rows.put(k, Map.of("r", Integer.toString(s.revision()), "s", s.sha())));
      jdbc.sql(
              """
              insert into omega_link_observed (observation_key, revision, value_sha256)
              select key, (value->>'r')::int, value->>'s' from jsonb_each(cast(:rows as jsonb))
              on conflict (observation_key) do update
                set revision = excluded.revision, value_sha256 = excluded.value_sha256
              """)
          .param("rows", OmegaCanonical.of(rows))
          .update();
    }
  }

  private final JdbcClient jdbc;
  private final OmegaLinkProperties props;
  private final String source;

  OmegaObservations(JdbcClient jdbc, OmegaLinkProperties props, String source) {
    this.jdbc = jdbc;
    this.props = props;
    this.source = source;
  }

  /** Everything new for session {@code d}. Call inside the transaction that stores the message. */
  Map<String, Object> session(LocalDate d, Instant now) {
    List<Map<String, Object>> out = new ArrayList<>();
    Instant close = closeOf(d);
    Map<String, Long> ids = instruments();
    Map<String, List<Bar>> history = new TreeMap<>();
    List<String> keys = new ArrayList<>();
    for (String symbol : props.sectors().keySet()) {
      List<Bar> bars = ids.containsKey(symbol) ? bars(ids.get(symbol), d) : List.of();
      history.put(symbol, bars);
      keys.add("quality|" + symbol);
      for (String kind : List.of("price", "candle", "liquidity")) {
        bars.forEach(b -> keys.add(kind + "|" + symbol + "|" + b.date()));
      }
    }
    Ledger ledger = new Ledger(keys);
    for (String symbol : props.sectors().keySet()) {
      List<Bar> bars = history.get(symbol);
      int last = bars.size() - 1;
      for (int i = Math.max(0, bars.size() - CORRECTION_BARS); i <= last; i++) {
        Bar b = bars.get(i);
        if (b.date().isBefore(props.from())) {
          continue;
        }
        Instant effective = closeOf(b.date());
        Instant available = later(effective, b.ingestedAt());
        add(
            ledger,
            out,
            "price",
            symbol,
            "auratrade-eod",
            b.date(),
            effective,
            available,
            available,
            Map.of("close", num(b.close())));
        add(
            ledger,
            out,
            "candle",
            symbol,
            "auratrade-eod",
            b.date(),
            effective,
            available,
            available,
            Map.of(
                "open", num(b.open()),
                "high", num(b.high()),
                "low", num(b.low()),
                "volume", num(BigDecimal.valueOf(b.volume()))));
      }
      boolean current = last >= 0 && bars.get(last).date().equals(d);
      if (current && props.assumedSpread() != null) {
        List<Bar> recent = bars.subList(Math.max(0, bars.size() - VALUE_BARS), bars.size());
        BigDecimal traded =
            recent.stream()
                .map(b -> b.close().multiply(BigDecimal.valueOf(b.volume())))
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(BigDecimal.valueOf(recent.size()), 2, RoundingMode.HALF_UP);
        Instant available = later(close, bars.get(last).ingestedAt());
        add(
            ledger,
            out,
            "liquidity",
            symbol,
            "auratrade-assumed-spread",
            d,
            close,
            available,
            available,
            Map.of("adv", num(traded), "spread", num(props.assumedSpread())));
      }
      quality(ledger, out, symbol, defect(bars, current), close, now);
    }
    out.addAll(news(ledger, now));
    ledger.save();
    return numbered(out);
  }

  /** News and events not sent yet, or empty. */
  Map<String, Object> alert(Instant now) {
    Ledger ledger = new Ledger(List.of());
    Map<String, Object> rows = numbered(news(ledger, now));
    ledger.save();
    return rows;
  }

  private static boolean defect(List<Bar> bars, boolean current) {
    if (!current) {
      return true;
    }
    int n = bars.size();
    // The same rule the paper broker uses: an unadjusted split or bonus is not a price move.
    return n > 1
        && CorporateActionGuard.check(bars.get(n - 2).close(), bars.get(n - 1).open()).isPresent();
  }

  /** Sent when a share has a defect, and once more when it is good again. */
  private void quality(
      Ledger ledger,
      List<Map<String, Object>> out,
      String symbol,
      boolean defect,
      Instant close,
      Instant now) {
    String key = "quality|" + symbol;
    String state = defect ? "1" : "0";
    String before = ledger.sent(key).map(Sent::sha).orElse("0");
    ledger.remember(key, 0, state);
    if (defect || !before.equals(state)) {
      Map<String, String> value = Map.of("defect", num(new BigDecimal(state)));
      out.add(row("quality", symbol, "auratrade-quality", 0, close, now, now, value, null));
    }
  }

  private List<Map<String, Object>> news(Ledger ledger, Instant now) {
    List<Map<String, Object>> out = new ArrayList<>();
    record Event(
        long id,
        String symbol,
        String sentiment,
        String severity,
        Instant published,
        Instant available,
        String hash) {}
    List<Event> rows =
        jdbc.sql(
                """
                select e.id, case when e.facts->>'scope' = 'MARKET' then 'MARKET' else i.trading_symbol end,
                       e.facts->>'sentiment', e.facts->>'severity', e.published_at,
                       greatest(e.source_available_at, e.published_at, e.created_at), d.content_hash
                from market_intelligence_event e
                join market_intelligence_source_document d on d.id = e.source_document_id
                left join instrument i on i.id = e.instrument_id and e.resolution_status = 'RESOLVED'
                where e.published_at is not null and e.source_available_at is not null
                  and coalesce(e.facts->>'sentiment', e.facts->>'severity') is not null
                  and (i.trading_symbol in (:symbols) or e.facts->>'scope' = 'MARKET')
                  and e.published_at >= :from and e.published_at < :until
                  and greatest(e.source_available_at, e.published_at, e.created_at) <= :now
                  and not exists (select 1 from omega_link_observed o
                                  where o.observation_key = 'event|' || e.id)
                order by e.id limit 200
                """)
            .param("symbols", props.sectors().keySet())
            .param("from", Timestamp.from(props.from().atStartOfDay(MarketZones.IST).toInstant()))
            .param(
                "until",
                Timestamp.from(props.to().plusDays(1).atStartOfDay(MarketZones.IST).toInstant()))
            .param("now", Timestamp.from(now))
            .query((rs, n) ->
                new Event(
                    rs.getLong(1),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getString(4),
                    rs.getTimestamp(5).toInstant(),
                    rs.getTimestamp(6).toInstant(),
                    rs.getString(7)))
            .list();
    for (Event e : rows) {
      Instant available = roundUp(e.available());
      number(e.sentiment(), "-1", "1")
          .filter(v -> !e.symbol().equals("MARKET"))
          .ifPresent(v ->
              out.add(
                  row(
                      "news",
                      e.symbol(),
                      "auratrade-news-" + e.id(),
                      0,
                      e.published(),
                      e.published(),
                      available,
                      Map.of("sentiment", num(v)),
                      e.hash())));
      number(e.severity(), "0", "1")
          .ifPresent(v ->
              out.add(
                  row(
                      "event",
                      e.symbol(),
                      "auratrade-news-" + e.id(),
                      0,
                      e.published(),
                      e.published(),
                      available,
                      Map.of("severity", num(v)),
                      e.hash())));
      ledger.remember("event|" + e.id(), 0, e.hash());
    }
    return out;
  }

  private static Optional<BigDecimal> number(String text, String low, String high) {
    if (text == null || !text.matches("-?[0-9]{1,3}(\\.[0-9]{1,8})?")) {
      return Optional.empty();
    }
    BigDecimal v = new BigDecimal(text);
    return v.compareTo(new BigDecimal(low)) < 0 || v.compareTo(new BigDecimal(high)) > 0
        ? Optional.empty()
        : Optional.of(v);
  }

  /** Adds the observation unless this value was already sent; a changed value is a correction. */
  private void add(
      Ledger ledger,
      List<Map<String, Object>> out,
      String kind,
      String symbol,
      String origin,
      LocalDate date,
      Instant effective,
      Instant published,
      Instant available,
      Map<String, String> value) {
    String key = kind + "|" + symbol + "|" + date;
    String sha = OmegaEnvelope.sha256(OmegaCanonical.of(value));
    Optional<Sent> sent = ledger.sent(key);
    if (sent.isPresent() && sent.get().sha().equals(sha)) {
      return;
    }
    int revision = sent.map(s -> s.revision() + 1).orElse(0);
    ledger.remember(key, revision, sha);
    out.add(row(kind, symbol, origin, revision, effective, published, available, value, null));
  }

  private static Map<String, Object> row(
      String kind,
      String symbol,
      String origin,
      int revision,
      Instant effective,
      Instant published,
      Instant available,
      Map<String, String> value,
      String hash) {
    Map<String, Object> row = new TreeMap<>();
    row.put("kind", kind);
    row.put("subject", symbol);
    row.put("source", origin);
    row.put("revision", Integer.toString(revision));
    row.put("effective_at", OmegaEnvelope.iso(effective));
    row.put("published_at", OmegaEnvelope.iso(published));
    row.put("available_at", OmegaEnvelope.iso(available));
    row.put("value", value);
    row.put("source_sha256", hash != null ? hash : OmegaEnvelope.sha256(OmegaCanonical.of(row)));
    return row;
  }

  private static Map<String, Object> numbered(List<Map<String, Object>> rows) {
    Map<String, Object> out = new TreeMap<>();
    for (int i = 0; i < rows.size(); i++) {
      out.put(String.format("%05d", i), rows.get(i));
    }
    return out;
  }

  /** Live NSE shares by symbol. A symbol that names two shares names none. */
  private Map<String, Long> instruments() {
    Map<String, Long> out = new TreeMap<>();
    jdbc.sql(
            """
            select trading_symbol, min(id) from instrument_live
            where exchange = 'NSE' and series = 'EQ' and isin is not null and trading_symbol in (:symbols)
              and last_seen_on = (select max(last_seen_on) from instrument_live where exchange = 'NSE')
            group by trading_symbol having count(*) = 1
            """)
        .param("symbols", props.sectors().keySet())
        .query((rs, n) -> out.put(rs.getString(1), rs.getLong(2)))
        .list();
    return out;
  }

  private List<Bar> bars(long instrumentId, LocalDate d) {
    List<Bar> newestFirst =
        jdbc.sql(
                """
                select ts, open, high, low, close, volume, ingested_at from candle
                where instrument_id = :id and source = :source and bar_interval = 'DAY' and ts < :until
                order by ts desc limit :n
                """)
            .param("id", instrumentId)
            .param("source", source)
            .param("until", Timestamp.from(d.plusDays(1).atStartOfDay(MarketZones.IST).toInstant()))
            .param("n", VALUE_BARS)
            .query((rs, n) ->
                new Bar(
                    rs.getTimestamp(1).toInstant().atZone(MarketZones.IST).toLocalDate(),
                    rs.getBigDecimal(2),
                    rs.getBigDecimal(3),
                    rs.getBigDecimal(4),
                    rs.getBigDecimal(5),
                    rs.getLong(6),
                    rs.getTimestamp(7).toInstant()))
            .list();
    return newestFirst.reversed();
  }

  static Instant closeOf(LocalDate d) {
    return d.atTime(TradingCalendar.SESSION_CLOSE).atZone(MarketZones.IST).toInstant();
  }

  private static Instant later(Instant a, Instant b) {
    return roundUp(a.isAfter(b) ? a : b);
  }

  /** Whole seconds, never earlier than the fact. */
  private static Instant roundUp(Instant at) {
    Instant floor = at.truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    return floor.equals(at) ? floor : floor.plusSeconds(1);
  }

  static String num(BigDecimal v) {
    return v.setScale(8, RoundingMode.HALF_UP).toPlainString();
  }
}
