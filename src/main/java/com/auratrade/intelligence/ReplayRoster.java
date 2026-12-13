package com.auratrade.intelligence;

import com.auratrade.marketdata.SimulationMasterData.HistoricalUniverse;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.ObjectMapper;

/** A qualified, dated instrument roster loaded from the isolated research database. */
record ReplayRoster(
    long observationId,
    Instant observedAt,
    String source,
    String sha256,
    Instant sourceAvailableAt,
    String availabilityEvidence,
    Instant capturedAt,
    Map<String, String> series) {
  static final String POLICY = "NSE_EQ_REGULAR_INTRADAY_V1";

  static Optional<ReplayRoster> load(
      JdbcClient jdbc,
      ObjectMapper json,
      LocalDate date,
      Instant open,
      HistoricalUniverse universe) {
    return jdbc.sql(
            """
            select observation_id, source_uri, source_sha256, source_available_at,
                   source_availability_evidence, captured_at, identities::text
            from replay_roster_evidence where session_date=:date and policy=:policy
            """)
        .param("date", date)
        .param("policy", POLICY)
        .query((rs, row) -> {
          long observation = rs.getLong("observation_id");
          Instant available = rs.getTimestamp("source_available_at").toInstant();
          if (observation != universe.observationId() || available.isAfter(open)) {
            throw new IllegalArgumentException(
                "Replay roster evidence does not match the known session");
          }
          var identities = json.readTree(rs.getString("identities"));
          if (identities.size() != universe.members().size()) {
            throw new IllegalArgumentException("Replay roster evidence is incomplete");
          }
          var series = new TreeMap<String, String>();
          for (var member : universe.members()) {
            var identity = identities.path(member.isin());
            String value = identity.path("series").asString(null);
            if (!member.symbol().equals(identity.path("symbol").asString(null))
                || !("EQ".equals(value) || "RR".equals(value) || "BE".equals(value))) {
              throw new IllegalArgumentException(
                  "Replay roster identity or series is unresolved: " + member.symbol());
            }
            series.put(member.isin(), value);
          }
          if (!series.containsValue("EQ")) {
            throw new IllegalArgumentException("Replay roster has no eligible EQ instruments");
          }
          return new ReplayRoster(
              observation,
              universe.observedAt(),
              rs.getString("source_uri"),
              rs.getString("source_sha256"),
              available,
              rs.getString("source_availability_evidence"),
              rs.getTimestamp("captured_at").toInstant(),
              Collections.unmodifiableMap(series));
        })
        .optional();
  }

  String exclusion(String isin) {
    return switch (series.get(isin)) {
      case "RR" -> "REIT_OUTSIDE_EQ_STRATEGY";
      case "BE" -> "TRADE_TO_TRADE_OUTSIDE_INTRADAY_STRATEGY";
      default -> null;
    };
  }
}
