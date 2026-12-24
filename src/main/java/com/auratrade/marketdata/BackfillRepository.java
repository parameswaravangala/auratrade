package com.auratrade.marketdata;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/** backfill_request and backfill_item (V8). Plain JDBC. */
class BackfillRepository {

  record Request(
      long id,
      String source,
      Interval interval,
      LocalDate from,
      LocalDate to,
      String series,
      String status,
      Instant createdAt,
      Instant finishedAt,
      String mode,
      String requestedBy) {
    boolean fillsMissing() {
      return "FILL_MISSING".equals(mode);
    }
  }

  record Item(
      long instrumentId,
      String tradingSymbol,
      String providerKey,
      int attempts,
      List<LocalDate> wanted) {}

  /** One share's missing sessions, to be added by a FILL_MISSING request. */
  record Fill(CandleRepository.Target target, List<LocalDate> wanted) {}

  /** Item counts by status for one request. */
  record Progress(long pending, long done, long failed, long candlesStored) {}

  private final JdbcClient jdbc;
  private final NamedParameterJdbcTemplate batch;
  private final org.springframework.transaction.support.TransactionTemplate transactions;

  BackfillRepository(JdbcClient jdbc, NamedParameterJdbcTemplate batch) {
    this(
        jdbc,
        batch,
        new org.springframework.transaction.support.TransactionTemplate(
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(
                java.util.Objects.requireNonNull(batch.getJdbcTemplate().getDataSource()))));
  }

  BackfillRepository(
      JdbcClient jdbc,
      NamedParameterJdbcTemplate batch,
      org.springframework.transaction.support.TransactionTemplate transactions) {
    this.jdbc = jdbc;
    this.batch = batch;
    this.transactions = transactions;
  }

  long createRequest(
      String source,
      Interval interval,
      LocalDate from,
      LocalDate to,
      String series,
      List<CandleRepository.Target> universe,
      Instant now) {
    return createRequest(source, interval, from, to, series, universe, now, false);
  }

  long createRequest(
      String source,
      Interval interval,
      LocalDate from,
      LocalDate to,
      String series,
      List<CandleRepository.Target> universe,
      Instant now,
      boolean correction) {
    return java.util.Objects.requireNonNull(
        transactions.execute(status -> {
          // Serialize creation for this provider and interval across application instances.
          jdbc.sql("select 1 from pg_advisory_xact_lock(hashtext(:key))")
              .param("key", "auratrade-backfill:" + source + ":" + interval.name())
              .query(Integer.class)
              .single();
          if (correction) {
            if (interval != Interval.DAY || !from.equals(to)) {
              throw new IllegalArgumentException("correction must be a single daily session");
            }
            var existing =
                requests(
                        "where status = 'PENDING' and source = :source and bar_interval = 'DAY'"
                            + " and date_from = :day and date_to = :day")
                    .param("source", source)
                    .param("day", from)
                    .query(BackfillRepository::request)
                    .list();
            if (!existing.isEmpty()) {
              throw new IllegalArgumentException("daily correction is still running");
            }
          } else if (interval == Interval.DAY && openRequest(source, interval).isPresent()) {
            throw new IllegalArgumentException("daily backfill is still running");
          }
          return insertRequest(source, interval, from, to, series, universe, now);
        }));
  }

  private long insertRequest(
      String source,
      Interval interval,
      LocalDate from,
      LocalDate to,
      String series,
      List<CandleRepository.Target> universe,
      Instant now) {
    long id =
        jdbc.sql(
                """
                insert into backfill_request (source, bar_interval, date_from, date_to, series,
                                              status, created_at)
                values (:source, :interval, :from, :to, :series, 'PENDING', :now)
                returning id
                """)
            .param("source", source)
            .param("interval", interval.name())
            .param("from", from)
            .param("to", to)
            .param("series", series)
            .param("now", Timestamp.from(now))
            .query(Long.class)
            .single();
    SqlParameterSource[] items =
        universe.stream()
            .map(t ->
                new MapSqlParameterSource()
                    .addValue("req", id)
                    .addValue("inst", t.instrumentId())
                    .addValue("symbol", t.tradingSymbol())
                    .addValue("key", t.providerKey())
                    .addValue("now", Timestamp.from(now)))
            .toArray(SqlParameterSource[]::new);
    batch.batchUpdate(
        """
        insert into backfill_item (request_id, instrument_id, trading_symbol, provider_key, status,
                                   updated_at)
        values (:req, :inst, :symbol, :key, 'PENDING', :now)
        """,
        items);
    return id;
  }

  static List<LocalDate> dates(java.sql.Array array) throws java.sql.SQLException {
    return array == null
        ? List.of()
        : java.util.Arrays.stream((java.sql.Date[]) array.getArray())
            .map(java.sql.Date::toLocalDate)
            .toList();
  }

  private static String literal(List<LocalDate> dates) {
    return dates.stream()
        .map(LocalDate::toString)
        .collect(java.util.stream.Collectors.joining(",", "{", "}"));
  }

  /** Creates FILL_MISSING requests, all or none: one per entry of {@code parts}, in that order. */
  List<Long> createFills(
      String source,
      Interval interval,
      String series,
      List<List<Fill>> parts,
      String digest,
      String by,
      Instant now) {
    return transactions.execute(status -> {
      lockCreation(source, interval);
      openRequest(source, interval)
          .ifPresent(r -> {
            throw new IllegalStateException(
                "Backfill " + r.id() + " is still open for " + interval + "; cancel it or wait.");
          });
      List<Long> ids = new java.util.ArrayList<>();
      for (List<Fill> part : parts) {
        var all = part.stream().flatMap(f -> f.wanted().stream()).sorted().toList();
        long id =
            insertRequest(source, interval, all.getFirst(), all.getLast(), series, List.of(), now);
        jdbc.sql(
                "update backfill_request set mode = 'FILL_MISSING', requested_by = :by,"
                    + " plan_digest = :digest where id = :id")
            .param("by", by)
            .param("digest", digest)
            .param("id", id)
            .update();
        batch.batchUpdate(
            """
            insert into backfill_item (request_id, instrument_id, trading_symbol, provider_key,
                                       status, updated_at, wanted)
            values (:req, :inst, :symbol, :key, 'PENDING', :now, cast(:wanted as date[]))
            """,
            part.stream()
                .map(f ->
                    new MapSqlParameterSource()
                        .addValue("req", id)
                        .addValue("inst", f.target().instrumentId())
                        .addValue("symbol", f.target().tradingSymbol())
                        .addValue("key", f.target().providerKey())
                        .addValue("now", Timestamp.from(now))
                        .addValue("wanted", literal(f.wanted())))
                .toArray(SqlParameterSource[]::new));
        ids.add(id);
      }
      return ids;
    });
  }

  private void lockCreation(String source, Interval interval) {
    jdbc.sql("select 1 from pg_advisory_xact_lock(hashtext(:key))")
        .param("key", "auratrade-backfill:" + source + ":" + interval.name())
        .query(Integer.class)
        .single();
  }

  /** Opens a finished or cancelled request again for its items that did not succeed. */
  void reopen(Request r, Instant now) {
    transactions.executeWithoutResult(status -> {
      lockCreation(r.source(), r.interval());
      openRequest(r.source(), r.interval())
          .ifPresent(open -> {
            throw new IllegalStateException(
                "Backfill " + open.id() + " is still open; cancel it or wait.");
          });
      jdbc.sql(
              """
              update backfill_item set status = 'PENDING', attempts = 0, last_error = null,
                     updated_at = :now where request_id = :id and status = 'FAILED'
              """)
          .param("now", Timestamp.from(now))
          .param("id", r.id())
          .update();
      int open =
          jdbc.sql(
                  """
                  update backfill_request set status = 'PENDING', finished_at = null
                  where id = :id and status in ('DONE_WITH_FAILURES', 'CANCELLED')
                    and exists (select 1 from backfill_item
                                where request_id = :id and status = 'PENDING')
                  """)
              .param("id", r.id())
              .update();
      if (open != 1) {
        throw new IllegalStateException("Backfill " + r.id() + " has nothing to retry.");
      }
    });
  }

  void markUnrecovered(long requestId, long instrumentId, List<LocalDate> dates) {
    jdbc.sql(
            """
            update backfill_item set unrecovered = cast(:dates as date[])
            where request_id = :req and instrument_id = :inst
            """)
        .param("dates", dates.isEmpty() ? null : literal(dates), java.sql.Types.VARCHAR)
        .param("req", requestId)
        .param("inst", instrumentId)
        .update();
  }

  /** Do not automatically repeat a range already queued or attempted, even after failure. */
  boolean hasAttemptedDailyRange(String source, long instrumentId, LocalDate from, LocalDate to) {
    return jdbc.sql(
            """
            select exists (
              select 1 from backfill_request r
              join backfill_item i on i.request_id = r.id
              where r.source = :source and r.bar_interval = 'DAY'
                and i.instrument_id = :id
                and r.date_from <= :from and r.date_to >= :to
                and r.status <> 'CANCELLED'
            )
            """)
        .param("source", source)
        .param("id", instrumentId)
        .param("from", from)
        .param("to", to)
        .query(Boolean.class)
        .single();
  }

  Optional<Request> openRequest(String source, Interval interval) {
    return requests("where status = 'PENDING' and source = :source and bar_interval = :interval")
        .param("source", source)
        .param("interval", interval.name())
        .query(BackfillRepository::request)
        .list()
        .stream()
        .findFirst();
  }

  /**
   * The last session any whole-market request of this interval asked for. A cancelled request
   * counts: its owner decided against those days.
   */
  Optional<LocalDate> lastRequestedSession(String source, Interval interval) {
    return jdbc.sql(
            "select date_to from backfill_request where source = :source"
                + " and bar_interval = :interval and mode = 'REPLACE' order by date_to desc limit 1")
        .param("source", source)
        .param("interval", interval.name())
        .query(LocalDate.class)
        .optional();
  }

  /**
   * The request to work on next: open DAY requests first (the EOD correction must not wait behind
   * days of intraday history, ADR 0078), then the oldest.
   */
  Optional<Request> nextOpenRequest(String source) {
    return jdbc
        .sql(
            "select id, source, bar_interval, date_from, date_to, series, status, created_at,"
                + " finished_at, mode, requested_by from backfill_request where status = 'PENDING' and source = :source"
                + " order by (bar_interval = 'DAY') desc,"
                + " (bar_interval = 'DAY' and date_from = date_to) desc,"
                + " case when bar_interval = 'DAY' and date_from = date_to then date_to end desc,"
                + " id limit 1")
        .param("source", source)
        .query(BackfillRepository::request)
        .list()
        .stream()
        .findFirst();
  }

  List<Request> recentRequests(int limit) {
    return jdbc.sql(
            "select id, source, bar_interval, date_from, date_to, series, status, created_at,"
                + " finished_at, mode, requested_by from backfill_request order by id desc limit :limit")
        .param("limit", limit)
        .query(BackfillRepository::request)
        .list();
  }

  private JdbcClient.StatementSpec requests(String where) {
    return jdbc.sql(
        "select id, source, bar_interval, date_from, date_to, series, status, created_at,"
            + " finished_at, mode, requested_by from backfill_request "
            + where
            + " order by id");
  }

  private static Request request(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
    return new Request(
        rs.getLong(1),
        rs.getString(2),
        Interval.valueOf(rs.getString(3)),
        rs.getObject(4, LocalDate.class),
        rs.getObject(5, LocalDate.class),
        rs.getString(6),
        rs.getString(7),
        rs.getTimestamp(8).toInstant(),
        rs.getTimestamp(9) == null ? null : rs.getTimestamp(9).toInstant(),
        rs.getString(10),
        rs.getString(11));
  }

  List<Item> pendingItems(long requestId, int limit) {
    return jdbc.sql(
            """
            select instrument_id, trading_symbol, provider_key, attempts, wanted from backfill_item
            where request_id = :req and status = 'PENDING'
            order by trading_symbol limit :limit
            """)
        .param("req", requestId)
        .param("limit", limit)
        .query((rs, n) ->
            new Item(
                rs.getLong(1),
                rs.getString(2),
                rs.getString(3),
                rs.getInt(4),
                dates(rs.getArray(5))))
        .list();
  }

  void markItem(
      long requestId,
      long instrumentId,
      String status,
      int attempts,
      int stored,
      String error,
      Instant now) {
    jdbc.sql(
            """
            update backfill_item set status = :status, attempts = :attempts,
                   candles_stored = :stored, last_error = :error, updated_at = :now
            where request_id = :req and instrument_id = :inst
            """)
        .param("status", status)
        .param("attempts", attempts)
        .param("stored", stored)
        .param("error", error)
        .param("now", Timestamp.from(now))
        .param("req", requestId)
        .param("inst", instrumentId)
        .update();
  }

  Progress progress(long requestId) {
    return jdbc.sql(
            """
            select count(*) filter (where status = 'PENDING'),
                   count(*) filter (where status = 'DONE'),
                   count(*) filter (where status = 'FAILED'),
                   coalesce(sum(candles_stored), 0)
            from backfill_item where request_id = :req
            """)
        .param("req", requestId)
        .query((rs, n) -> new Progress(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)))
        .single();
  }

  void finishRequest(long requestId, String status, Instant now) {
    jdbc.sql("update backfill_request set status = :status, finished_at = :now where id = :req")
        .param("status", status)
        .param("now", Timestamp.from(now))
        .param("req", requestId)
        .update();
  }

  List<String> failedSymbols(long requestId, int limit) {
    return jdbc.sql(
            """
            select trading_symbol || ': ' || coalesce(last_error, '?') from backfill_item
            where request_id = :req and status = 'FAILED' order by trading_symbol limit :limit
            """)
        .param("req", requestId)
        .param("limit", limit)
        .query(String.class)
        .list();
  }
}
