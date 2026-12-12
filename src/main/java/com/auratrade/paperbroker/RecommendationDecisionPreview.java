package com.auratrade.paperbroker;

import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.time.MarketClock;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Audited selection rehearsal. This class has no broker or order-writing dependency. */
@Service
public class RecommendationDecisionPreview {
  public record Candidate(
      long recommendationId,
      int revision,
      long instrumentId,
      String symbol,
      String strategy,
      String version,
      String state,
      Integer rank,
      String runStatus,
      BigDecimal coverage,
      String evaluationStatus,
      Instant observedAt,
      Instant publishedAt,
      Instant validUntil,
      boolean warnings,
      boolean heldOrPending,
      List<String> validatedEventTraceIds) {}

  public record Decision(
      Candidate candidate,
      String outcome,
      String reason,
      RecommendationRiskEvidence.Check marketEvidence) {}

  public record Preview(
      UUID id, long accountId, int policyRevision, Instant asOf, List<Decision> decisions) {}

  private final JdbcClient jdbc;
  private final AccountExecutionPolicy policies;
  private final AuditLog audit;
  private final MarketClock clock;
  private final RecommendationRiskEvidence riskEvidence;

  public RecommendationDecisionPreview(
      JdbcClient jdbc,
      AccountExecutionPolicy policies,
      AuditLog audit,
      MarketClock clock,
      RecommendationRiskEvidence riskEvidence) {
    this.jdbc = jdbc;
    this.policies = policies;
    this.audit = audit;
    this.clock = clock;
    this.riskEvidence = riskEvidence;
  }

  @Transactional(isolation = Isolation.REPEATABLE_READ)
  public Preview evaluate(long accountId, String actor) {
    var policy = policies.get(accountId);
    if (policy.entrySource() != AccountExecutionPolicy.EntrySource.RECOMMENDATION_PREVIEW) {
      throw new IllegalStateException("enable recommendation preview policy first");
    }
    Instant now = clock.instant();
    List<Candidate> candidates =
        jdbc.sql(
                """
                select h.id,r.revision,h.instrument_id,e.symbol,h.strategy_id,h.strategy_version,
                       r.state,r.rank_in_run,s.status,s.coverage_pct,e.evaluation_status,
                       r.observed_at,r.published_at,r.valid_until,r.warnings <> '[]'::jsonb,
                       (exists(select 1 from paper_position p where p.account_id=:account
                                 and p.instrument_id=h.instrument_id)
                        or exists(select 1 from paper_order o where o.account_id=:account
                                 and o.instrument_id=h.instrument_id
                                 and o.status in ('PROPOSED','APPROVED'))),
                       array(select item->>'traceId' from jsonb_array_elements(e.validated_events) item
                             where item->>'traceId' is not null order by item->>'traceId')
                from recommendation h
                join lateral (
                  select * from recommendation_revision x
                  where x.recommendation_id=h.id and x.published_at<=:now
                  order by x.revision desc limit 1
                ) r on true
                join strategy_run s on s.id=r.run_id
                join strategy_evaluation e on e.run_id=r.run_id and e.instrument_id=r.instrument_id
                where h.style=:style
                  and h.signal_session >= (cast(:now as timestamptz) at time zone 'Asia/Kolkata')::date - 7
                order by r.rank_in_run nulls last,r.published_at desc,h.strategy_id,h.id
                limit 100
                """)
            .param("account", accountId)
            .param("style", policy.tradingStyle().name())
            .param("now", Timestamp.from(now))
            .query((rs, n) ->
                new Candidate(
                    rs.getLong(1),
                    rs.getInt(2),
                    rs.getLong(3),
                    rs.getString(4),
                    rs.getString(5),
                    rs.getString(6),
                    rs.getString(7),
                    rs.getObject(8, Integer.class),
                    rs.getString(9),
                    rs.getBigDecimal(10),
                    rs.getString(11),
                    rs.getTimestamp(12).toInstant(),
                    rs.getTimestamp(13).toInstant(),
                    rs.getTimestamp(14).toInstant(),
                    rs.getBoolean(15),
                    rs.getBoolean(16),
                    List.of((String[]) rs.getArray(17).getArray())))
            .list();
    var instruments =
        candidates.stream()
            .filter(c -> blocker(c, now) == null)
            .map(Candidate::instrumentId)
            .distinct()
            .toList();
    var checks = riskEvidence.check(instruments, policy.tradingStyle(), now);
    var preview =
        new Preview(
            UUID.randomUUID(),
            accountId,
            policy.revision(),
            now,
            classify(candidates, now, checks));
    audit.record(
        actor,
        "RECOMMENDATION_DECISION_PREVIEW",
        "PAPER_ACCOUNT",
        accountId,
        accountId,
        AuditLog.details(
            "preview",
            preview,
            "horizon",
            policy.tradingStyle().name(),
            "decisionAt",
            now.toString(),
            "executionEnabled",
            false));
    return preview;
  }

  /** Rank order is deterministic, not a comparison of uncalibrated strategy scores. */
  static List<Decision> classify(
      List<Candidate> candidates, Instant now, Map<Long, RecommendationRiskEvidence.Check> checks) {
    List<Decision> result = new ArrayList<>();
    Set<Long> seen = new HashSet<>();
    for (Candidate c : candidates) {
      String reason = blocker(c, now);
      var market = checks.get(c.instrumentId());
      if (reason == null)
        reason = market == null ? "MARKET_EVIDENCE_UNAVAILABLE" : market.blocker();
      if (reason == null && !seen.add(c.instrumentId())) reason = "DUPLICATE_INSTRUMENT";
      result.add(
          new Decision(
              c,
              reason == null ? "ELIGIBLE_FOR_FURTHER_REVIEW" : "BLOCKED",
              reason == null ? "PAPER_PREVIEW_ONLY" : reason,
              market));
    }
    return List.copyOf(result);
  }

  private static String blocker(Candidate c, Instant now) {
    if (!"PUBLISHED".equals(c.state())) {
      return switch (c.state()) {
        case "INVALIDATED", "EXPIRED" -> c.state();
        case "STALE" -> "STALE_RECOMMENDATION";
        default -> "NOT_PUBLISHED";
      };
    }
    if (!c.validUntil().isAfter(now)) return "EXPIRED";
    if (c.publishedAt().isAfter(now) || c.observedAt().isAfter(now)) return "FUTURE_EVIDENCE";
    if (!"COMPLETED".equals(c.runStatus())
        || c.coverage().compareTo(BigDecimal.valueOf(100)) != 0) {
      return "INCOMPLETE_RUN";
    }
    if (!"PASSED".equals(c.evaluationStatus())) return "EVALUATION_NOT_PASSED";
    if (c.rank() == null || c.rank() < 1 || c.rank() > 5) return "OUTSIDE_TOP_FIVE";
    if (c.warnings()) return "UNREVIEWED_WARNINGS";
    if (c.heldOrPending()) return "HELD_OR_PENDING";
    return null;
  }
}
