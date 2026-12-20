package com.auratrade.operations;

import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.platform.jobs.ScheduledJob;
import com.auratrade.platform.time.MarketZones;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Isolated research only. One immutable snapshot per completed IST day and policy. */
@Component
@Profile({"dev", "restricted"})
public class ShadowLearning implements ScheduledJob {
  public record Policy(
      long revision,
      boolean autoTrain,
      int cadenceDays,
      int lookbackDays,
      int minimumInstruments,
      int minimumSamples,
      int holdoutPct) {}

  public record Day(
      LocalDate date,
      int instruments,
      double breadth,
      int company,
      int macro,
      int globalNews,
      int failures,
      List<Long> examples) {
    double[] features() {
      return new double[] {
        1,
        2 * breadth - 1,
        Math.log1p(company),
        Math.log1p(macro),
        Math.log1p(globalNews),
        Math.log1p(failures)
      };
    }
  }

  public record Result(
      String algorithm,
      String state,
      int train,
      int holdout,
      Double baselineBrier,
      Double candidateBrier,
      double[] weights,
      int company,
      int macro,
      int globalNews,
      int failures) {}

  private final JdbcClient db;
  private final Clock clock;
  private final JobRunner runner;
  private static final JsonMapper JSON = JsonMapper.builder().build();

  public ShadowLearning(JdbcClient db, Clock clock, JobRunner runner) {
    this.db = db;
    this.clock = clock;
    this.runner = runner;
  }

  public Policy policy() {
    return db.sql(
            """
            select revision,(settings->>'autoTrain')::boolean,(settings->>'cadenceDays')::int,(settings->>'lookbackDays')::int,
            (settings->>'minimumInstruments')::int,(settings->>'minimumSamples')::int,(settings->>'holdoutPct')::int
            from workspace_config_revision where scope='learning' order by revision desc limit 1
            """)
        .query((r, i) ->
            new Policy(
                r.getLong(1),
                r.getBoolean(2),
                r.getInt(3),
                r.getInt(4),
                r.getInt(5),
                r.getInt(6),
                r.getInt(7)))
        .single();
  }

  public String name() {
    return "shadow-learning";
  }

  public String purpose() {
    return "Compare next-session breadth models on archived daily data. No trading or automatic deployment.";
  }

  public String otherTriggers() {
    return "Checks hourly when opted in. One snapshot per day and policy.";
  }

  public boolean enabled() {
    return policy().autoTrain();
  }

  @Scheduled(cron = "0 15 * * * *", zone = "Asia/Kolkata")
  public void scheduled() {
    if (runner.executionEnabled() && enabled()) runner.run(this, Trigger.SCHEDULE);
  }

  public Optional<JobWindow> plan(Optional<LocalDate> previous) {
    var p = policy();
    if (!p.autoTrain()) return Optional.empty();
    var end = LocalDate.now(clock.withZone(MarketZones.IST)).minusDays(1);
    boolean done =
        db.sql(
                "select exists(select 1 from shadow_experiment where revision=:revision and (cutoff>=:day))")
            .param("revision", p.revision())
            .param("day", end.minusDays(p.cadenceDays() - 1L))
            .query(Boolean.class)
            .single();
    return done
        ? Optional.empty()
        : Optional.of(new JobWindow(end.minusDays(p.lookbackDays() - 1L), end));
  }

  public JobOutcome execute(JobWindow window) {
    var p = policy();
    if (!p.autoTrain() || !window.from().equals(window.to().minusDays(p.lookbackDays() - 1L)))
      throw new IllegalStateException("Learning policy changed. Plan again.");
    var days = dataset(window, p);
    Result result = fit(days, p);
    int inserted =
        db.sql(
                """
                insert into shadow_experiment(revision,cutoff,data,result)
                select :revision,:day,cast(:data as jsonb),cast(:result as jsonb) where :revision=(select max(revision) from workspace_config_revision where scope='learning')
                on conflict(revision,cutoff) do nothing
                """)
            .param("revision", p.revision())
            .param("day", window.to())
            .param("data", JSON.writeValueAsString(days))
            .param("result", JSON.writeValueAsString(result))
            .update();
    return new JobOutcome(
        inserted,
        0,
        inserted == 0
            ? "Skipped duplicate or superseded policy"
            : result.state() + " · " + days.size() + " observations · policy " + p.revision());
  }

  private List<Day> dataset(JobWindow window, Policy p) {
    Instant from = window.from().atStartOfDay(MarketZones.IST).toInstant(),
        until = window.to().plusDays(1).atStartOfDay(MarketZones.IST).toInstant();
    return db.sql(
            """
            with daily as (
            select (ts at time zone 'Asia/Kolkata')::date as session_day,count(*) instruments,avg((close>open)::int) breadth
            from candle where bar_interval='DAY' and source='UPSTOX' and ts>=:start and ts<:end
            and ingested_at<ts+interval '24 hours' and ingested_at>=ts
            group by 1 having count(*)>=:minimum
            ), facts as (
            select (d.source_seen_at at time zone 'Asia/Kolkata')::date as session_day,
            count(distinct d.id) filter(where e.instrument_id is not null) company,
            count(distinct d.id) filter(where e.event_type='MACRO_OR_POLICY') macro,
            count(distinct d.id) filter(where d.source_name in ('GDELT DOC','World Bank Indicators')) worldwide,
            (array_agg(distinct d.id order by d.id))[1 : 10] examples
            from market_intelligence_source_document d join market_intelligence_event e on e.source_document_id=d.id
            where d.source_seen_at>=:start and d.source_seen_at<:end and d.ingestion_status='NORMALIZED'
            and d.source_available_at<=d.source_seen_at
            and greatest(d.ingested_at,e.created_at)<date_trunc('day',d.source_seen_at,'Asia/Kolkata')+interval '24 hours'
            group by 1
            ), incidents as (
            select (finished_at at time zone 'Asia/Kolkata')::date as session_day,count(*) failures from job_run
            where status in ('FAILED','PARTIAL') and finished_at>=:start and finished_at<:end and job_name<>'shadow-learning'
            group by 1
            )
            select session_day,instruments,breadth,company,macro,worldwide,failures,examples
            from daily left join facts using(session_day) left join incidents using(session_day) order by session_day
            """)
        .param("start", Timestamp.from(from))
        .param("end", Timestamp.from(until))
        .param("minimum", p.minimumInstruments())
        .query((r, i) ->
            new Day(
                r.getObject(1, LocalDate.class),
                r.getInt(2),
                r.getDouble(3),
                r.getInt(4),
                r.getInt(5),
                r.getInt(6),
                r.getInt(7),
                r.getArray(8) == null ? List.of() : List.of((Long[]) r.getArray(8).getArray())))
        .list();
  }

  static Result fit(List<Day> days, Policy p) {
    int count = Math.max(0, days.size() - 1), test = count * p.holdoutPct() / 100, n = count - test;
    double[] w = new double[6];
    int[] totals = new int[4];
    int positive = 0;
    for (int i = 0; i < count; i++) {
      Day d = days.get(i);
      totals[0] += d.company();
      totals[1] += d.macro();
      totals[2] += d.globalNews();
      totals[3] += d.failures();
      if (i < n && days.get(i + 1).breadth() > 0.5) positive++;
    }
    String state = "INSUFFICIENT_HISTORY";
    Double baseline = null, candidate = null;
    if (count >= p.minimumSamples() && test > 0 && n > 0) {
      if (positive == 0 || positive == n) state = "ONE_CLASS";
      else {
        double rate = (double) positive / n;
        for (int epoch = 0; epoch < 200; epoch++) {
          double[] grad = new double[6];
          for (int i = 0; i < n; i++) {
            double[] x = days.get(i).features();
            double err = predict(w, x) - (days.get(i + 1).breadth() > 0.5 ? 1 : 0);
            for (int j = 0; j < w.length; j++) grad[j] += err * x[j];
          }
          for (int j = 0; j < w.length; j++)
            w[j] -= 0.03 * (grad[j] / n + (j == 0 ? 0 : 0.01 * w[j]));
        }
        double b = 0, c = 0;
        for (int i = n; i < count; i++) {
          int label = days.get(i + 1).breadth() > 0.5 ? 1 : 0;
          b += Math.pow(rate - label, 2);
          c += Math.pow(predict(w, days.get(i).features()) - label, 2);
        }
        baseline = b / test;
        candidate = c / test;
        state = candidate < baseline ? "LOWER_ERROR" : "NO_IMPROVEMENT";
      }
    }
    return new Result(
        "breadth-logit-v1",
        state,
        n,
        test,
        baseline,
        candidate,
        w,
        totals[0],
        totals[1],
        totals[2],
        totals[3]);
  }

  private static double predict(double[] w, double[] x) {
    double score = 0;
    for (int j = 0; j < x.length; j++) score += w[j] * x[j];
    return 1 / (1 + Math.exp(-score));
  }
}
