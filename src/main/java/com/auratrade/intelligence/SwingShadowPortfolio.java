package com.auratrade.intelligence;

import com.auratrade.backtest.ReplayCapitalModel;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
final class SwingShadowPortfolio {
  record Report(
      LocalDate session,
      Instant evaluatedThrough,
      long eligibleSignals,
      String executionPolicy,
      ReplayCapitalModel.Settings assumptions,
      ReplayCapitalModel.Result result) {}

  private record Saved(
      long recommendationId,
      long instrumentId,
      int rank,
      BigDecimal score,
      JsonNode inputs,
      JsonNode outcome) {
    ReplayCapitalModel.Event event(
        Instant time, boolean entry, BigDecimal price, long volume, BigDecimal fraction) {
      JsonNode plan = inputs.required("plan");
      return new ReplayCapitalModel.Event(
          recommendationId,
          instrumentId,
          time,
          entry,
          price,
          plan.required("stop").decimalValue(),
          rank,
          score,
          plan.required("entry").required("maxPrice").decimalValue(),
          volume,
          fraction);
    }
  }

  private record MarkKey(long instrument, Instant at) {}

  private final JdbcClient jdbc;
  private final ObjectMapper json;

  SwingShadowPortfolio(JdbcClient jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  Report value(LocalDate session, Instant cutoff, ReplayCapitalModel.Settings settings) {
    List<Saved> cohort =
        jdbc.sql(
                """
                select shadow.recommendation_id,h.instrument_id,coalesce(r.rank_in_run,2147483647) as rank,
                       e.score,shadow.inputs::text,shadow.result::text
                from swing_shadow_replay shadow
                join recommendation h on h.id=shadow.recommendation_id
                join recommendation_revision r on r.recommendation_id=shadow.recommendation_id
                  and r.revision=shadow.publication_revision
                join strategy_evaluation e on e.run_id=r.run_id and e.instrument_id=r.instrument_id
                where h.signal_session=:session and shadow.evaluated_through=:cutoff
                  and shadow.execution_policy=:policy
                order by shadow.recommendation_id
                """)
            .param("session", session)
            .param("cutoff", Timestamp.from(cutoff))
            .param("policy", SwingShadowReplay.POLICY)
            .query((row, n) ->
                new Saved(
                    row.getLong("recommendation_id"),
                    row.getLong("instrument_id"),
                    row.getInt("rank"),
                    row.getBigDecimal("score"),
                    json.readTree(row.getString("inputs")),
                    json.readTree(row.getString("result"))))
            .list();

    var events = new ArrayList<ReplayCapitalModel.Event>();
    var times = new TreeSet<Instant>();
    var marks = new HashMap<MarkKey, Set<BigDecimal>>();
    for (Saved signal : cohort) {
      Map<LocalDate, Long> volumes = new HashMap<>();
      for (JsonNode bar : signal.inputs().required("dailyBars")) {
        LocalDate date = LocalDate.parse(bar.required("session").asString());
        Instant at = close(date);
        times.add(at);
        volumes.put(date, bar.required("volume").asLong());
        var key = new MarkKey(signal.instrumentId(), at);
        marks
            .computeIfAbsent(key, ignored -> new HashSet<>())
            .add(bar.required("close").decimalValue().stripTrailingZeros());
      }
      JsonNode outcome = signal.outcome();
      if (outcome.required("entryDate").isNull()) continue;
      LocalDate entry = LocalDate.parse(outcome.required("entryDate").asString());
      events.add(
          signal.event(
              close(entry),
              true,
              outcome.required("entryPrice").decimalValue(),
              volumes.getOrDefault(entry, 0L),
              null));
      JsonNode exits = outcome.required("exits");
      String state = outcome.required("state").asString();
      for (int i = 0; i < exits.size(); i++) {
        JsonNode exit = exits.get(i);
        LocalDate date = LocalDate.parse(exit.required("date").asString());
        boolean last = i == exits.size() - 1 && "CLOSED".equals(state);
        events.add(
            signal.event(
                close(date),
                false,
                exit.required("price").decimalValue(),
                volumes.getOrDefault(date, 0L),
                last ? null : exit.required("fraction").decimalValue()));
      }
      if ("DATA_GAP".equals(state)) {
        Instant missingAt = close(LocalDate.parse(outcome.required("missingSession").asString()));
        events.add(signal.event(missingAt, false, null, 0, null));
      }
    }
    var verifiedMarks =
        marks.entrySet().stream()
            .filter(row -> row.getValue().size() == 1)
            .map(row ->
                new ReplayCapitalModel.Mark(
                    row.getKey().instrument(), row.getKey().at(), row.getValue().iterator().next()))
            .toList();
    return new Report(
        session,
        cutoff,
        cohort.size(),
        ReplayCapitalModel.EXECUTION_POLICY,
        settings,
        ReplayCapitalModel.calculateDaily(settings, events, verifiedMarks, List.copyOf(times)));
  }

  private static Instant close(LocalDate session) {
    return session.atTime(TradingCalendar.SESSION_CLOSE).atZone(MarketZones.IST).toInstant();
  }
}
