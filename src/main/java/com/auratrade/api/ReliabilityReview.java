package com.auratrade.api;

import java.time.Instant;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Shadow only. Predict log runtime from each job's earlier completed runs. Hold out the newest
 * fifth and compare against an unchanging training median.
 */
@RestController
@Profile({"dev", "restricted"})
class ReliabilityReview {
  private final JdbcClient db;

  ReliabilityReview(JdbcClient db) {
    this.db = db;
  }

  record Review(
      String job,
      long revision,
      int samples,
      int failed,
      int heldOut,
      Instant latest,
      Double thresholdSeconds,
      int outliers,
      Double baselineError,
      Double candidateError) {}

  @GetMapping("/api/v1/operations/reliability")
  List<Review> review() {
    return db.sql(
            """
            with policy as (
            select revision,(settings->>'minimumRuns')::int minimum_runs,
            (settings->>'deviations')::int deviations,(settings->>'historyRuns')::int history_runs
            from workspace_config_revision where scope='monitoring' order by revision desc limit 1
            ), recent as (
            select id,job_name,status,finished_at,extract(epoch from finished_at-started_at)::float8 seconds
            from job_run where finished_at>=started_at and status in ('SUCCEEDED','FAILED','PARTIAL')
            order by finished_at desc,id desc limit 10000
            ), numbered as (
            select *,row_number() over(partition by job_name order by finished_at desc,id desc) rn from recent
            ), sample as (
            select *,count(*) over(partition by job_name)::int n from numbered cross join policy where rn<=history_runs
            ), fit as (
            select job_name,avg(ln(1+seconds)) mu,stddev_samp(ln(1+seconds)) sigma,
            percentile_cont(0.5) within group(order by seconds) baseline,
            max(finished_at) cutoff
            from sample where rn>n/5 and n>=minimum_runs group by job_name
            ), scored as (
            select s.*,exp(mu+deviations*sigma)-1 boundary,baseline,exp(mu)-1 prediction,
            (rn<=n/5 and finished_at>cutoff) holdout from sample s left join fit using(job_name)
            )
            select job_name,revision,n,count(*) filter(where status<>'SUCCEEDED') failed,
            count(*) filter(where holdout) held,max(finished_at) latest,
            max(boundary) boundary,count(*) filter(where holdout and seconds>boundary) outliers,
            avg(abs(seconds-baseline)) filter(where holdout) baseline_error,
            avg(abs(seconds-prediction)) filter(where holdout) candidate_error
            from scored group by job_name,revision,n order by outliers desc,failed desc,job_name
            """)
        .query((r, i) ->
            new Review(
                r.getString("job_name"),
                r.getLong("revision"),
                r.getInt("n"),
                r.getInt("failed"),
                r.getInt("held"),
                r.getTimestamp("latest").toInstant(),
                r.getObject("boundary", Double.class),
                r.getInt("outliers"),
                r.getObject("baseline_error", Double.class),
                r.getObject("candidate_error", Double.class)))
        .list();
  }
}
