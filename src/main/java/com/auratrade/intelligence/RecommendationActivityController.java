package com.auratrade.intelligence;

import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated research evidence, independent of trading and transport acknowledgements. */
@RestController
@RequestMapping("/api/v1/recommendations")
final class RecommendationActivityController {
  private final JdbcClient jdbc;

  RecommendationActivityController(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  record Activity(
      long id,
      long recommendationId,
      int revision,
      String symbol,
      String strategy,
      String version,
      String style,
      String state,
      String reason,
      Instant publishedAt) {}

  @GetMapping("/activity")
  List<Activity> activity() {
    return jdbc.sql(
            """
            select o.id,h.id,r.revision,i.trading_symbol,h.strategy_id,h.strategy_version,
                   h.style,r.state,r.change_reason,r.published_at
            from recommendation_outbox o
            join recommendation_revision r on r.recommendation_id=o.recommendation_id
              and r.revision=o.revision
            join recommendation h on h.id=r.recommendation_id
            join instrument i on i.id=h.instrument_id
            order by o.recorded_at desc,o.id desc limit 100
            """)
        .query((rs, n) ->
            new Activity(
                rs.getLong(1),
                rs.getLong(2),
                rs.getInt(3),
                rs.getString(4),
                rs.getString(5),
                rs.getString(6),
                rs.getString(7),
                rs.getString(8),
                rs.getString(9),
                rs.getTimestamp(10).toInstant()))
        .list();
  }

  @GetMapping("/{id}/history")
  List<RecommendationHistoryReader.Revision> history(@PathVariable long id) {
    return new RecommendationHistoryReader(jdbc).history(id, Integer.MAX_VALUE, 100);
  }
}
