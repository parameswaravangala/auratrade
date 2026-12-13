package com.auratrade.intelligence;

import com.auratrade.context.NewsEventContextProvider;
import com.auratrade.context.PointInTimeContextProvider;
import com.auratrade.marketdata.LiveCandleUpdate;
import com.auratrade.marketdata.RecordedMarketReactionReader;
import com.auratrade.marketdata.SimulationMasterData;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.news.MarketReactionBenchmark;
import com.auratrade.platform.time.MarketClock;
import com.auratrade.strategy.IntradayDescriptors;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Stores immutable research evaluations; deliberately does not publish recommendations. */
@Service
class IntradayRunRecorder {
  private final IntradayWindowReader reader;
  private final StrategyRunRepository runs;
  private final JdbcClient jdbc;
  private final ObjectMapper json;
  private final MarketClock clock;
  private final TradingCalendar calendar;
  private final NewsEventContextProvider news;
  private final ObjectProvider<SimulationMasterData> master;

  IntradayRunRecorder(
      IntradayWindowReader reader,
      StrategyRunRepository runs,
      JdbcClient jdbc,
      ObjectMapper json,
      MarketClock clock,
      TradingCalendar calendar,
      NewsEventContextProvider news,
      ObjectProvider<SimulationMasterData> master) {
    this.reader = reader;
    this.runs = runs;
    this.jdbc = jdbc;
    this.json = json;
    this.clock = clock;
    this.calendar = calendar;
    this.news = news;
    this.master = master;
  }

  record Ranked(long instrumentId, String symbol, int score, int rank) {}

  record Recorded(long runId, String strategy, String status, List<Ranked> topFive) {}

  private record PriorRegime(long id, long readSeq, String state, boolean complete) {}

  private record Evaluated(
      IntradayWindowReader.Member member,
      IntradayWindowEvaluator.Outcome outcome,
      CandidateNews news,
      List<ActiveSetup> activeSetups) {}

  record ActiveSetup(
      long recommendationId,
      int revision,
      long instrumentId,
      String strategy,
      Instant publishedAt) {}

  record CandidateNews(
      Instant decisionAt,
      String availability,
      List<PointInTimeContextProvider.Evidence> evidence,
      List<MarketReactionBenchmark.AsOfResult> reactions) {}

  record MaterialEvent(
      String source, String recordId, String eventType, String materiality, Instant availableAt) {}

  @Transactional(isolation = Isolation.REPEATABLE_READ)
  public List<Recorded> record(Instant start, String source) {
    Instant started = clock.instant();
    if (start.plusSeconds(60).isAfter(started)) {
      throw new IllegalArgumentException("Window has not closed");
    }
    return storeWindow(reader.read(start, source), started, false);
  }

  /** Accepts an already resolved window from an isolated historical datasource adapter. */
  @Transactional(isolation = Isolation.REPEATABLE_READ)
  public List<Recorded> recordWindow(IntradayWindowReader.Window window) {
    Instant started = clock.instant();
    if (window.start().plusSeconds(60).isAfter(started)) {
      throw new IllegalArgumentException("Window has not closed");
    }
    return storeWindow(window, started, true);
  }

  private List<Recorded> storeWindow(
      IntradayWindowReader.Window window, Instant started, boolean historical) {
    if (window.members().isEmpty()) {
      throw new IllegalArgumentException("Current membership snapshot unavailable");
    }
    Instant decisionAt = window.start().plusSeconds(60);
    var active = activeSetups(window, decisionAt);
    List<Evaluated> evaluated = new ArrayList<>();
    for (var member : window.members()) {
      if (member.instrumentId() == null) continue;
      String exclusion =
          historical && window.roster() != null ? window.roster().exclusion(member.isin()) : null;
      if (exclusion != null) {
        for (var descriptor : IntradayDescriptors.all()) {
          evaluated.add(
              new Evaluated(
                  member,
                  new IntradayWindowEvaluator.Outcome(
                      descriptor.id(), descriptor.version(), "SKIPPED", exclusion, null, null),
                  null,
                  List.of()));
        }
        continue;
      }
      var outcomes =
          IntradayWindowEvaluator.evaluate(member.instrumentId(), window.start(), member.history());
      var memberActive =
          active.stream().filter(a -> a.instrumentId() == member.instrumentId()).toList();
      CandidateNews context = null;
      if (!memberActive.isEmpty() || outcomes.stream().anyMatch(o -> o.plan() != null)) {
        context = candidateNews(member.isin(), decisionAt, window.source(), historical);
      }
      for (var outcome : outcomes) {
        var relevant =
            memberActive.stream().filter(a -> a.strategy().equals(outcome.strategyId())).toList();
        evaluated.add(
            new Evaluated(
                member,
                outcome,
                outcome.plan() == null && relevant.isEmpty() ? null : context,
                relevant));
      }
    }
    List<Recorded> result = new ArrayList<>();
    for (var descriptor : IntradayDescriptors.all()) {
      List<Evaluated> rows =
          evaluated.stream().filter(e -> e.outcome().strategyId().equals(descriptor.id())).toList();
      result.add(store(window, descriptor, rows, started));
    }
    return List.copyOf(result);
  }

  private List<ActiveSetup> activeSetups(IntradayWindowReader.Window window, Instant decisionAt) {
    return jdbc.sql(
            """
            select h.id,p.revision,h.instrument_id,h.strategy_id,p.published_at
            from recommendation h
            cross join lateral (
              select * from recommendation_revision where recommendation_id=h.id
                and published_at<:decision order by revision desc limit 1
            ) p
            join intraday_run_window w on w.run_id=p.run_id
            where h.style='INTRADAY' and p.state='PUBLISHED' and p.valid_until>:decision
              and h.signal_session=:session and w.candle_source=:source
            order by h.id
            """)
        .param("decision", Timestamp.from(decisionAt))
        .param("session", window.session())
        .param("source", window.source())
        .query((rs, n) ->
            new ActiveSetup(
                rs.getLong(1),
                rs.getInt(2),
                rs.getLong(3),
                rs.getString(4),
                rs.getTimestamp(5).toInstant()))
        .list();
  }

  private CandidateNews candidateNews(
      String isin, Instant decisionAt, String source, boolean historical) {
    String subject = "NSE:" + isin;
    var evidence =
        historical
            ? master.getObject().newsAt(subject, decisionAt)
            : news.asOf(subject, decisionAt).evidence();
    var bounded = boundedNews(decisionAt, evidence);
    var events = materialEvents(bounded, json);
    if (events.isEmpty()) return bounded;
    Duration horizon = Duration.ofHours(1);
    Instant from = decisionAt.minus(Duration.ofHours(25));
    var samples =
        historical
            ? master.getObject().reactionSamples(isin, from, decisionAt, source)
            : RecordedMarketReactionReader.read(jdbc, isin, from, decisionAt, source);
    var benchmarkSamples =
        samples.stream()
            .map(s ->
                new MarketReactionBenchmark.Sample(
                    s.observedAt(), s.securityPrice(), s.benchmarkPrice()))
            .toList();
    var reactions =
        events.stream()
            .map(event ->
                MarketReactionBenchmark.evaluateAsOf(
                    UUID.fromString(event.recordId()),
                    event.availableAt(),
                    decisionAt,
                    horizon,
                    BigDecimal.valueOf(100),
                    benchmarkSamples))
            .toList();
    return new CandidateNews(decisionAt, bounded.availability(), bounded.evidence(), reactions);
  }

  static CandidateNews boundedNews(
      Instant decisionAt, List<PointInTimeContextProvider.Evidence> evidence) {
    var eligible =
        evidence.stream()
            .filter(
                e -> e.sourceAvailableAt() != null && !e.sourceAvailableAt().isAfter(decisionAt))
            .filter(e -> e.ingestedAt() != null && !e.ingestedAt().isAfter(decisionAt))
            .filter(e -> e.publishedAt() == null || !e.publishedAt().isAfter(decisionAt))
            .filter(e -> e.eventAt() == null || !e.eventAt().isAfter(decisionAt))
            .filter(e -> !e.retraction())
            .filter(e ->
                e.timestampQuality() == PointInTimeContextProvider.TimestampQuality.VERIFIED
                    || e.timestampQuality()
                        == PointInTimeContextProvider.TimestampQuality.PROVIDER_ASSERTED)
            .toList();
    String availability =
        eligible.isEmpty()
            ? "UNAVAILABLE"
            : eligible.stream().anyMatch(e -> "STALE".equals(e.qualityStatus()))
                ? "STALE"
                : eligible.stream().anyMatch(e -> "PARTIAL".equals(e.qualityStatus()))
                    ? "PARTIAL"
                    : "AVAILABLE";
    return new CandidateNews(decisionAt, availability, eligible, List.of());
  }

  /** Source-declared materiality only; no sentiment inference or recommendation authority. */
  static List<MaterialEvent> materialEvents(CandidateNews news, ObjectMapper json) {
    Instant cutoff = news.decisionAt().minus(Duration.ofHours(24));
    List<MaterialEvent> result = new ArrayList<>();
    for (var evidence : news.evidence()) {
      if (!"event-ledger-v1".equals(evidence.schemaVersion())
          || !"VALID".equals(evidence.qualityStatus())
          || evidence.sourceAvailableAt().isBefore(cutoff)) {
        continue;
      }
      var payload = json.readTree(evidence.payloadJson());
      String materiality = payload.path("materiality").asText();
      String eventType = payload.path("eventType").asText();
      if (("HIGH".equals(materiality) || "MEDIUM".equals(materiality)) && !eventType.isBlank()) {
        result.add(
            new MaterialEvent(
                evidence.source(),
                evidence.sourceRecordId(),
                eventType,
                materiality,
                evidence.sourceAvailableAt()));
      }
    }
    return List.copyOf(result);
  }

  record ImpactReview(long recommendationId, int revision, String direction, UUID traceId) {}

  /** Observed post-publication material moves warrant review, not automatic state changes. */
  static List<ImpactReview> impactReviews(CandidateNews news, List<ActiveSetup> setups) {
    List<ImpactReview> reviews = new ArrayList<>();
    for (var setup : setups) {
      for (var assessment : news.reactions()) {
        var reaction = assessment.reaction();
        if (reaction.outcome() == MarketReactionBenchmark.Outcome.MATERIAL_MOVE
            && reaction.marketReactionAt().isAfter(setup.publishedAt())
            && !reaction.marketReactionAt().isAfter(news.decisionAt())) {
          reviews.add(
              new ImpactReview(
                  setup.recommendationId(),
                  setup.revision(),
                  reaction.abnormalMoveBps().signum() < 0 ? "NEGATIVE" : "POSITIVE",
                  reaction.traceId()));
        }
      }
    }
    return List.copyOf(reviews);
  }

  private Recorded store(
      IntradayWindowReader.Window window,
      IntradayDescriptors.Planned descriptor,
      List<Evaluated> rows,
      Instant started) {
    String descriptorJson = json.writeValueAsString(descriptor.descriptor());
    String parameters = "{\"policy\":\"experimental-intraday-research-v1\"}";
    runs.ensureVersion(
        descriptor.id(),
        descriptor.version(),
        descriptor.id(),
        descriptor.note(),
        descriptorJson,
        parameters,
        started);
    int covered =
        (int) rows.stream().filter(e -> !e.outcome().status().equals("NOT_EVALUATED")).count();
    int passed = (int) rows.stream().filter(e -> e.outcome().status().equals("PASSED")).count();
    int skipped = (int) rows.stream().filter(e -> e.outcome().status().equals("SKIPPED")).count();
    int count = window.members().size();
    BigDecimal coverage =
        BigDecimal.valueOf(covered * 100L)
            .divide(BigDecimal.valueOf(count), 2, RoundingMode.HALF_UP);
    String status = covered == count && count == 500 ? "COMPLETED" : "PARTIAL";
    String universeJson =
        json.writeValueAsString(
            window.members().stream().map(m -> m.isin() + ":" + m.instrumentId()).toList());
    var priorSession = calendar.previousTradingDay(window.session());
    var regime =
        jdbc.sql(
                """
                select s.id,s.read_seq,s.state,s.complete
                from regime_snapshot s join instrument i on i.id=s.index_instrument_id
                where s.methodology_id='nifty-trend' and s.methodology_version='1.0.0'
                  and s.session_date=:session and s.computed_at<=:now
                  and i.exchange='NSE' and i.trading_symbol='NIFTY'
                  and s.candle_source='UPSTOX'
                order by s.read_seq desc limit 1
                """)
            .param("session", priorSession)
            .param("now", Timestamp.from(started))
            .query((rs, n) ->
                new PriorRegime(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getBoolean(4)))
            .optional();
    Map<String, Object> inputsEvidence =
        Map.of(
            "window", window.start().toString(),
            "source", window.source(),
            "universeHash", hash(universeJson),
            "candleHash", hash(json.writeValueAsString(window.members())),
            "candidateNewsHash",
                hash(json.writeValueAsString(rows.stream().map(Evaluated::news).toList())),
            "activeSetupsHash",
                hash(json.writeValueAsString(rows.stream().map(Evaluated::activeSetups).toList())),
            "regimePolicy", "PRIOR_EOD_LONG_GATE_V1",
            "regimeSnapshotId", regime.map(PriorRegime::id).orElse(0L));
    if (window.roster() != null) {
      inputsEvidence = new TreeMap<>(inputsEvidence);
      inputsEvidence.put("replayRosterPolicy", ReplayRoster.POLICY);
      inputsEvidence.put("replayRoster", window.roster());
    }
    String inputs = json.writeValueAsString(inputsEvidence);
    String inputHash = hash(inputs);
    String key = hash(descriptor.ref() + "|" + inputHash);
    List<Ranked> ranked = rank(rows);
    var existing = runs.findByIdempotencyKey(key);
    if (existing.isPresent()) {
      return new Recorded(existing.orElseThrow().id(), descriptor.id(), status, ranked);
    }
    Instant completed = clock.instant();
    long runId =
        runs.insertRun(
                new StrategyRunRepository.RunInsert(
                    descriptor.id(),
                    descriptor.version(),
                    window.session(),
                    status,
                    window.source(),
                    "NIFTY500",
                    count,
                    hash(universeJson),
                    window.session(),
                    regime.map(PriorRegime::readSeq).orElse(0L),
                    json.writeValueAsString(regime.stream().map(PriorRegime::id).toList()),
                    inputs,
                    inputHash,
                    key,
                    rows.size(),
                    covered,
                    passed,
                    0,
                    covered - passed - skipped,
                    rows.size() - covered,
                    skipped,
                    0,
                    coverage,
                    null,
                    status.equals("PARTIAL") ? "Incomplete universe or candle coverage" : null,
                    null,
                    "intraday-research-v1",
                    started,
                    completed))
            .orElseThrow();
    runs.insertEvaluations(
        runId,
        rows.stream()
            .map(e ->
                new StrategyRunRepository.EvaluationInsert(
                    e.member().instrumentId(),
                    e.member().symbol(),
                    e.outcome().status(),
                    BigDecimal.valueOf(
                        e.outcome().plan() == null ? 0 : e.outcome().plan().ruleScore()),
                    e.outcome().explanation(),
                    json.writeValueAsString(List.of(e.outcome().explanation())),
                    e.outcome().plan() == null ? null : json.writeValueAsString(e.outcome().plan()),
                    null))
            .toList(),
        window.start().plusSeconds(60));
    jdbc.sql(
            """
            insert into intraday_run_window
              (run_id,window_start,window_end,membership_date,candle_source)
            values (:id,:start,:end,:date,:source)
            """)
        .param("id", runId)
        .param("start", Timestamp.from(window.start()))
        .param("end", Timestamp.from(window.start().plusSeconds(60)))
        .param("date", window.session())
        .param("source", window.source())
        .update();
    for (var row : rows) {
      persistEvidence(runId, window.start(), row, completed);
    }
    return new Recorded(runId, descriptor.id(), status, ranked);
  }

  private void persistEvidence(long runId, Instant start, Evaluated row, Instant observed) {
    LiveCandleUpdate latest =
        row.member().history().stream()
            .filter(c -> c.candle().ts().equals(start))
            .findFirst()
            .orElse(null);
    var bar = latest == null ? null : latest.candle();
    jdbc.sql(
            """
            insert into intraday_evaluation_evidence
              (run_id,instrument_id,candle_time,observed_at,open,high,low,close,volume,
               volume_complete,evidence)
            values (:run,:id,:time,:observed,:open,:high,:low,:close,:volume,
                    :complete,cast(:evidence as jsonb))
            """)
        .param("run", runId)
        .param("id", row.member().instrumentId())
        .param("time", bar == null ? null : Timestamp.from(start))
        .param("observed", bar == null ? null : Timestamp.from(observed))
        .param("open", bar == null ? null : bar.open())
        .param("high", bar == null ? null : bar.high())
        .param("low", bar == null ? null : bar.low())
        .param("close", bar == null ? null : bar.close())
        .param("volume", bar == null ? null : bar.volume())
        .param("complete", latest != null && latest.volumeComplete())
        .param(
            "evidence",
            json.writeValueAsString(
                row.news() == null
                    ? Map.of("history", row.member().history(), "outcome", row.outcome())
                    : Map.of(
                        "history", row.member().history(),
                        "outcome", row.outcome(),
                        "candidateNews", row.news(),
                        "materialEventsForReview", materialEvents(row.news(), json),
                        "activeSetupsForReview", row.activeSetups(),
                        "impactReviews", impactReviews(row.news(), row.activeSetups()))))
        .update();
  }

  private static List<Ranked> rank(List<Evaluated> rows) {
    var ordered =
        rows.stream()
            .filter(e -> e.outcome().plan() != null)
            .sorted(
                Comparator.<Evaluated>comparingInt(e -> e.outcome().plan().ruleScore())
                    .reversed()
                    .thenComparing(e -> e.member().symbol())
                    .thenComparingLong(e -> e.member().instrumentId()))
            .limit(5)
            .toList();
    List<Ranked> ranked = new ArrayList<>();
    for (var e : ordered) {
      ranked.add(
          new Ranked(
              e.member().instrumentId(),
              e.member().symbol(),
              e.outcome().plan().ruleScore(),
              ranked.size() + 1));
    }
    return List.copyOf(ranked);
  }

  private static String hash(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }
}
