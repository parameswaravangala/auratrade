package com.auratrade.news;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Dispatches eligible reviewed-source evidence to private specialists. */
@Service
public class SpecialistValidationDispatch {
  public record Workload(long queued, long inFlight) {}

  private static final String ELIGIBLE =
      """
      from market_intelligence_assessment a
      join market_intelligence_event e on e.id = a.event_id
      join market_intelligence_source_document s on s.id = e.source_document_id
      left join market_intelligence_shadow_review r on r.event_id = e.id
      where a.stage = 'PRELIMINARY'
        and s.source_name in (:sources) and s.ingestion_status = 'NORMALIZED'
        and s.source_available_at <= s.source_seen_at
        and e.source_available_at <= s.source_seen_at
        and s.source_seen_at <= :now and a.screened_at <= :now
        and (e.event_at is null or e.event_at <= :now)
        and (e.published_at is null or e.published_at <= :now)
        and e.interpretation_status = 'NOT_REQUESTED'
      """;
  private static final String WAITING =
      """
      (r.event_id is null or (r.automatic and (
        (r.attempts < 2 and r.state = 'RETRYABLE')
        or (r.state = 'RUNNING' and r.lease_until < :now))))
      """;

  private final JdbcClient jdbc;
  private final Clock clock;
  private final SpecialistValidationControl control;
  private final MarketIntelligenceShadowReview specialist;
  private final IndependentSpecialistVerification verification;
  private final List<String> sources;
  private final boolean jobsEnabled;

  SpecialistValidationDispatch(
      JdbcClient jdbc,
      Clock clock,
      SpecialistValidationControl control,
      ObjectProvider<MarketIntelligenceShadowReview> specialist,
      IndependentSpecialistVerification verification,
      @Value("${auratrade.news.automatic-validation.qualified-sources:}") String sources,
      @Value("${auratrade.jobs.enabled:false}") boolean jobsEnabled) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.control = control;
    this.specialist = specialist.getIfAvailable();
    this.verification = verification;
    this.sources =
        Arrays.stream(sources.split(","))
            .map(String::strip)
            .filter(source -> !source.isEmpty())
            .distinct()
            .toList();
    this.jobsEnabled = jobsEnabled;
  }

  boolean screensSource(String sourceName) {
    return sources.contains(sourceName);
  }

  public boolean available() {
    return jobsEnabled && specialist != null && !sources.isEmpty() && verification.ready(sources);
  }

  public Workload workload() {
    var running =
        jdbc.sql(
                """
                select count(*) from market_intelligence_shadow_review
                 where state = 'RUNNING' and automatic and lease_until > :now
                """)
            .param("now", Timestamp.from(clock.instant()))
            .query(Long.class)
            .single();
    long queued =
        sources.isEmpty()
            ? 0
            : eligible("select count(*) " + ELIGIBLE + " and " + WAITING)
                .query(Long.class)
                .single();
    return new Workload(queued, running);
  }

  @Scheduled(fixedDelay = 60_000)
  void dispatch() {
    if (!jobsEnabled || specialist == null || sources.isEmpty()) {
      return;
    }
    verification.verifyCompletedDrafts(sources);
    if (!control.setting().enabled() || !verification.ready(sources)) {
      return;
    }
    List<UUID> pending =
        eligible(
                "select e.trace_id "
                    + ELIGIBLE
                    + " and "
                    + WAITING
                    + " order by a.screened_at, e.id limit 10")
            .query(UUID.class)
            .list();
    for (UUID traceId : pending) {
      specialist.reviewAutomatically(traceId);
    }
    verification.verifyCompletedDrafts(sources);
  }

  private JdbcClient.StatementSpec eligible(String sql) {
    return jdbc.sql(sql).param("sources", sources).param("now", Timestamp.from(clock.instant()));
  }
}
