package com.auratrade.intelligence;

import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.time.MarketClock;
import com.auratrade.platform.time.MarketZones;
import com.auratrade.strategy.PlanExecutor;
import com.auratrade.strategy.StoredTradePlan;
import com.auratrade.strategy.TradePlan;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
class SwingShadowReplay {
  static final String POLICY = "DAILY_PLAN_OHLC_V1";

  record Snapshot(
      long id,
      long recommendationId,
      int revision,
      String symbol,
      String strategy,
      String version,
      Instant evaluatedThrough,
      String policy,
      JsonNode result) {}

  private record Publication(
      long id,
      int revision,
      long runId,
      long instrument,
      String symbol,
      String strategy,
      String version,
      String provider,
      String inputHash,
      String plan,
      Instant publishedAt,
      Instant entryDeadline) {}

  record DailyInput(
      LocalDate session,
      BigDecimal open,
      BigDecimal high,
      BigDecimal low,
      BigDecimal close,
      long volume,
      Instant observedAt,
      Instant confirmedAt) {
    PlanExecutor.Bar bar() {
      return new PlanExecutor.Bar(session, open, high, low, close);
    }
  }

  private record Outcome(
      String state,
      LocalDate missingSession,
      String missingReason,
      LocalDate entryDate,
      BigDecimal entryPrice,
      List<PlanExecutor.Exit> exits,
      BigDecimal openFraction,
      LocalDate markSession,
      BigDecimal mark,
      BigDecimal realizedGrossPerOriginalShare,
      BigDecimal unrealizedGrossPerOriginalShare) {}

  private final JdbcClient jdbc;
  private final ObjectMapper json;
  private final TradingCalendar calendar;
  private final MarketClock clock;

  SwingShadowReplay(
      JdbcClient jdbc, ObjectMapper json, TradingCalendar calendar, MarketClock clock) {
    this.jdbc = jdbc;
    this.json = json;
    this.calendar = calendar;
    this.clock = clock;
  }

  List<Snapshot> latest(LocalDate session) {
    return jdbc.sql(
            """
            select distinct on (shadow.recommendation_id) shadow.id,shadow.recommendation_id,
                   shadow.publication_revision,shadow.evaluated_through,shadow.execution_policy,
                   shadow.result::text,e.symbol,h.strategy_id,h.strategy_version
            from swing_shadow_replay shadow
            join recommendation h on h.id=shadow.recommendation_id
            join recommendation_revision r on r.recommendation_id=shadow.recommendation_id
              and r.revision=shadow.publication_revision
            join strategy_evaluation e on e.run_id=r.run_id and e.instrument_id=r.instrument_id
            where h.signal_session=:session
            order by shadow.recommendation_id,shadow.evaluated_through desc,shadow.id desc
            """)
        .param("session", session)
        .query((row, n) ->
            new Snapshot(
                row.getLong("id"),
                row.getLong("recommendation_id"),
                row.getInt("publication_revision"),
                row.getString("symbol"),
                row.getString("strategy_id"),
                row.getString("strategy_version"),
                row.getTimestamp("evaluated_through").toInstant(),
                row.getString("execution_policy"),
                json.readTree(row.getString("result"))))
        .list();
  }

  @Transactional
  public List<Snapshot> replay(LocalDate session, Instant asOf) {
    if (asOf.isAfter(clock.instant())) {
      throw new IllegalArgumentException("The evaluation cutoff is in the future");
    }
    return jdbc
        .sql(
            """
            select distinct on (h.id) h.id,r.revision,r.run_id,h.instrument_id,e.symbol,
                   h.strategy_id,h.strategy_version,s.provider,s.input_hash,e.trade_plan::text,
                   r.published_at,least(r.valid_until,coalesce(terminal.published_at,r.valid_until)) as entry_deadline
            from recommendation h
            join recommendation_revision r on r.recommendation_id=h.id
            join strategy_evaluation e on e.run_id=r.run_id and e.instrument_id=h.instrument_id
            join strategy_run s on s.id=r.run_id
            left join lateral (
              select t.published_at
              from recommendation_revision t
              where t.recommendation_id=h.id and t.revision>r.revision and t.published_at<=:cutoff
                and t.state in ('EXPIRED','WITHDRAWN','INVALIDATED','STALE')
              order by t.revision limit 1
            ) terminal on true
            where h.style='SWING' and h.signal_session=:session and r.state='PUBLISHED'
              and r.published_at<=:cutoff
            order by h.id,r.revision
            """)
        .param("session", session)
        .param("cutoff", Timestamp.from(asOf))
        .query((row, n) ->
            new Publication(
                row.getLong("id"),
                row.getInt("revision"),
                row.getLong("run_id"),
                row.getLong("instrument_id"),
                row.getString("symbol"),
                row.getString("strategy_id"),
                row.getString("strategy_version"),
                row.getString("provider"),
                row.getString("input_hash"),
                row.getString("trade_plan"),
                row.getTimestamp("published_at").toInstant(),
                row.getTimestamp("entry_deadline").toInstant()))
        .list()
        .stream()
        .map(publication ->
            existing(publication, asOf).orElseGet(() -> calculate(publication, asOf)))
        .toList();
  }

  private Snapshot calculate(Publication publication, Instant asOf) {
    TradePlan plan = StoredTradePlan.decode(json, publication.plan());
    var publicationTime = publication.publishedAt().atZone(MarketZones.IST);
    LocalDate anchor = publicationTime.toLocalDate();
    if (!calendar.isTradingDay(anchor)
        || publicationTime.toLocalTime().isBefore(TradingCalendar.SESSION_OPEN)) {
      anchor = calendar.previousTradingDay(anchor);
    }
    LocalDate deadline = publication.entryDeadline().atZone(MarketZones.IST).toLocalDate();
    int entryWindow =
        plan.entry().type() == TradePlan.EntryType.NEXT_OPEN ? 1 : plan.entry().validSessions();
    int eligible = entryDays(anchor, publication.entryDeadline(), entryWindow);
    if (eligible == 0)
      return save(publication, asOf, anchor, List.of(), empty("EXPIRED_UNENTERED", null, null));

    LocalDate from = anchor;
    int warmup =
        switch (plan.trailing()) {
          case TradePlan.TrailingRule.None ignored -> 0;
          case TradePlan.TrailingRule.Ema ema -> ema.period();
          case TradePlan.TrailingRule.Atr atr -> atr.period() + 1;
        };
    for (int day = 0; day < warmup; day++) from = calendar.previousTradingDay(from);
    LocalDate marketDate = asOf.atZone(MarketZones.IST).toLocalDate();
    if (asOf.isBefore(close(marketDate))) marketDate = marketDate.minusDays(1);
    LocalDate through = anchor;
    for (long i = 0;
        i < (long) eligible + plan.maxHoldSessions() && through.isBefore(marketDate);
        i++) {
      through = calendar.nextTradingDay(through);
    }
    if (through.isAfter(marketDate)) through = marketDate;
    var daily = daily(publication, from, through, asOf);
    var adjustments = adjustments(publication, from, through, asOf);

    var pinned = new ArrayList<DailyInput>();
    LocalDate gap = null;
    String reason = null;
    for (var day : calendar.tradingDaysBetween(from, through)) {
      var input = daily.get(day);
      if (calendar.isSpecialSession(day)) {
        reason = "SPECIAL_SESSION";
      } else if (adjustments.contains(day)) {
        reason = "CORPORATE_ACTION";
      } else if (input == null) {
        reason = "CONFIRMED_DAILY_BAR_UNAVAILABLE";
      } else if (input.volume() == 0) {
        reason = "NO_TRADED_VOLUME";
      } else {
        pinned.add(input);
        continue;
      }
      gap = day;
      break;
    }

    if (pinned.size() <= warmup) {
      return save(
          publication,
          asOf,
          anchor,
          pinned,
          empty(gap == null ? "AWAITING_ENTRY" : "DATA_GAP", gap, reason));
    }
    var entry = plan.entry();
    var bounded =
        new TradePlan(
            new TradePlan.Entry(entry.type(), entry.trigger(), entry.maxPrice(), eligible),
            plan.stop(),
            plan.stopReason(),
            plan.targets(),
            plan.trailing(),
            plan.invalidation(),
            plan.maxHoldSessions());
    var outcome =
        PlanExecutor.execute(bounded, pinned.stream().map(DailyInput::bar).toList(), warmup);
    var last = pinned.getLast();
    boolean entryExhausted =
        pinned.size() - warmup - 1 >= eligible || !last.session().isBefore(deadline);
    String state =
        switch (outcome.status()) {
          case CLOSED -> "CLOSED";
          case OPEN -> gap == null ? "OPEN" : "DATA_GAP";
          case NOT_FILLED ->
              entryExhausted ? "EXPIRED_UNENTERED" : gap == null ? "AWAITING_ENTRY" : "DATA_GAP";
        };
    boolean marked = "OPEN".equals(state);
    BigDecimal realized =
        outcome.entryPrice() == null
            ? null
            : outcome.exits().stream()
                .map(exit -> exit.price().subtract(outcome.entryPrice()).multiply(exit.fraction()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    return save(
        publication,
        asOf,
        anchor,
        pinned,
        new Outcome(
            state,
            "DATA_GAP".equals(state) ? gap : null,
            "DATA_GAP".equals(state) ? reason : null,
            outcome.entryDate().orElse(null),
            outcome.entryPrice(),
            outcome.exits(),
            outcome.openFraction(),
            marked ? last.session() : null,
            marked ? last.close() : null,
            realized,
            marked
                ? last.close().subtract(outcome.entryPrice()).multiply(outcome.openFraction())
                : null));
  }

  private int entryDays(LocalDate anchor, Instant deadline, int limit) {
    int days = 0;
    LocalDate date = anchor;
    while (days < limit && close(date).isBefore(deadline)) {
      LocalDate next = calendar.nextTradingDay(date);
      if (close(next).isAfter(deadline)) break;
      date = next;
      days++;
    }
    return days;
  }

  private static Instant close(LocalDate session) {
    return session.atTime(TradingCalendar.SESSION_CLOSE).atZone(MarketZones.IST).toInstant();
  }

  private static Outcome empty(String state, LocalDate gap, String reason) {
    return new Outcome(
        state, gap, reason, null, null, List.of(), BigDecimal.ZERO, null, null, null, null);
  }

  private Map<LocalDate, DailyInput> daily(
      Publication publication, LocalDate from, LocalDate through, Instant cutoff) {
    return jdbc
        .sql(
            """
            select (ts at time zone 'Asia/Kolkata')::date as session,
                   open,high,low,close,volume,ingested_at,history_confirmed_at
            from candle
            where instrument_id=:instrument and source=:provider and bar_interval='DAY'
              and ts>=:from and ts<:until and history_confirmed_at<=:cutoff and ingested_at<=:cutoff
            """)
        .param("instrument", publication.instrument())
        .param("provider", publication.provider())
        .param("from", Timestamp.from(from.atStartOfDay(MarketZones.IST).toInstant()))
        .param(
            "until", Timestamp.from(through.plusDays(1).atStartOfDay(MarketZones.IST).toInstant()))
        .param("cutoff", Timestamp.from(cutoff))
        .query((row, n) ->
            new DailyInput(
                row.getObject("session", LocalDate.class),
                row.getBigDecimal("open"),
                row.getBigDecimal("high"),
                row.getBigDecimal("low"),
                row.getBigDecimal("close"),
                row.getLong("volume"),
                row.getTimestamp("ingested_at").toInstant(),
                row.getTimestamp("history_confirmed_at").toInstant()))
        .stream()
        .collect(Collectors.toMap(DailyInput::session, Function.identity()));
  }

  private Set<LocalDate> adjustments(
      Publication publication, LocalDate from, LocalDate through, Instant cutoff) {
    return Set.copyOf(
        jdbc.sql(
                """
                select ex_date from (
                  select distinct on (ex_date) ex_date,removed
                  from price_adjustment_observation
                  where instrument_id=:instrument and candle_source=:provider
                    and ex_date>=:from and ex_date<=:through and observed_at<=:cutoff
                  order by ex_date,observed_at desc,id desc
                ) active where not removed
                """)
            .param("instrument", publication.instrument())
            .param("provider", publication.provider())
            .param("from", from)
            .param("through", through)
            .param("cutoff", Timestamp.from(cutoff))
            .query(LocalDate.class)
            .list());
  }

  private Snapshot save(
      Publication publication,
      Instant asOf,
      LocalDate anchor,
      List<DailyInput> bars,
      Outcome outcome) {
    var inputs =
        Map.of(
            "runId",
            publication.runId(),
            "inputHash",
            publication.inputHash(),
            "provider",
            publication.provider(),
            "publishedAt",
            publication.publishedAt(),
            "anchor",
            anchor,
            "entryDeadline",
            publication.entryDeadline(),
            "plan",
            json.readTree(publication.plan()),
            "dailyBars",
            bars);
    jdbc.sql(
            """
            insert into swing_shadow_replay
              (recommendation_id,publication_revision,evaluated_through,execution_policy,inputs,result)
            values (:id,:revision,:cutoff,:policy,cast(:inputs as jsonb),cast(:result as jsonb))
            on conflict (recommendation_id,publication_revision,evaluated_through,execution_policy) do nothing
            """)
        .param("id", publication.id())
        .param("revision", publication.revision())
        .param("cutoff", Timestamp.from(asOf))
        .param("policy", POLICY)
        .param("inputs", json.writeValueAsString(inputs))
        .param("result", json.writeValueAsString(outcome))
        .update();
    return existing(publication, asOf).orElseThrow();
  }

  private Optional<Snapshot> existing(Publication publication, Instant asOf) {
    return jdbc.sql(
            """
            select id,result::text from swing_shadow_replay
            where recommendation_id=:id and publication_revision=:revision
              and evaluated_through=:cutoff and execution_policy=:policy
            """)
        .param("id", publication.id())
        .param("revision", publication.revision())
        .param("cutoff", Timestamp.from(asOf))
        .param("policy", POLICY)
        .query((row, n) ->
            new Snapshot(
                row.getLong("id"),
                publication.id(),
                publication.revision(),
                publication.symbol(),
                publication.strategy(),
                publication.version(),
                asOf,
                POLICY,
                json.readTree(row.getString("result"))))
        .optional();
  }
}
