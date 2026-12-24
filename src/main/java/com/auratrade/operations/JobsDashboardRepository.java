package com.auratrade.operations;

import com.auratrade.operations.JobsDashboardCalculator.BackfillRow;
import com.auratrade.operations.JobsDashboardCalculator.LockRow;
import com.auratrade.platform.jobs.JobRunRepository.JobRun;
import com.auratrade.platform.jobs.JobRunRepository.Status;
import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Read-only queries for the jobs dashboard (ADR 0080) over job_run and job_lock (V7) and
 * backfill_request and backfill_item (V8). Never writes.
 */
class JobsDashboardRepository {

  private final JdbcClient jdbc;

  JobsDashboardRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** The newest {@code perJob} runs of every job, newest first, by job name. */
  Map<String, List<JobRun>> recentRuns(int perJob) {
    return jdbc
        .sql(
            """
            select id, job_name, trigger_type, window_from, window_to, status, items_ok,
                   items_failed, detail, started_at, finished_at
            from (select r.*, row_number() over (partition by job_name
                                                  order by started_at desc, id desc) as rn
                  from job_run r) t
            where rn <= :perJob
            order by job_name, started_at desc, id desc
            """)
        .param("perJob", perJob)
        .query(JobsDashboardRepository::run)
        .list()
        .stream()
        .collect(Collectors.groupingBy(JobRun::jobName, Collectors.toList()));
  }

  /** Runs started at or after {@code since}, newest first, at most {@code limit}. */
  List<JobRun> runsSince(Instant since, int limit) {
    return jdbc.sql(
            """
            select id, job_name, trigger_type, window_from, window_to, status, items_ok,
                   items_failed, detail, started_at, finished_at
            from job_run where started_at >= :since
            order by started_at desc, id desc limit :limit
            """)
        .param("since", Timestamp.from(since))
        .param("limit", limit)
        .query(JobsDashboardRepository::run)
        .list();
  }

  private static final String IN_PERIOD =
      " from job_run where job_name = :job and started_at >= :since and started_at < :until";

  private JdbcClient.StatementSpec inPeriod(String sql, String job, Instant since, Instant until) {
    return jdbc.sql(sql)
        .param("job", job)
        .param("since", Timestamp.from(since))
        .param("until", Timestamp.from(until));
  }

  /** Runs of one job started in [since, until), newest first; every outcome when it is null. */
  List<JobRun> runs(String job, Instant since, Instant until, Status status, int limit) {
    return inPeriod(
            "select id, job_name, trigger_type, window_from, window_to, status, items_ok,"
                + " items_failed, detail, started_at, finished_at"
                + IN_PERIOD
                + " and (cast(:status as text) is null or status = :status)"
                + " order by started_at desc, id desc limit :limit",
            job,
            since,
            until)
        .param("status", status == null ? null : status.name())
        .param("limit", limit)
        .query(JobsDashboardRepository::run)
        .list();
  }

  JobHistory.Summary summary(String job, Instant since, Instant until) {
    String seconds = "extract(epoch from finished_at - started_at)";
    return inPeriod(
            "select count(*), count(*) filter (where status = 'SUCCEEDED'),"
                + " count(*) filter (where status = 'PARTIAL'),"
                + " count(*) filter (where status = 'FAILED'),"
                + " count(*) filter (where status = 'RUNNING'),"
                + " coalesce(sum(items_ok), 0), coalesce(sum(items_failed), 0),"
                + " round(percentile_cont(0.5) within group (order by "
                + seconds
                + "))::bigint, round(max("
                + seconds
                + "))::bigint"
                + IN_PERIOD,
            job,
            since,
            until)
        .query((rs, n) ->
            new JobHistory.Summary(
                rs.getLong(1),
                rs.getLong(2),
                rs.getLong(3),
                rs.getLong(4),
                rs.getLong(5),
                rs.getLong(6),
                rs.getLong(7),
                rs.getObject(8, Long.class),
                rs.getObject(9, Long.class)))
        .single();
  }

  /** Outcomes per IST day, oldest first. */
  List<JobHistory.Day> days(String job, Instant since, Instant until) {
    return inPeriod(
            "select (started_at at time zone 'Asia/Kolkata')::date,"
                + " count(*) filter (where status = 'SUCCEEDED'),"
                + " count(*) filter (where status = 'PARTIAL'),"
                + " count(*) filter (where status = 'FAILED'),"
                + " count(*) filter (where status = 'RUNNING')"
                + IN_PERIOD
                + " group by 1 order by 1",
            job,
            since,
            until)
        .query((rs, n) ->
            new JobHistory.Day(
                rs.getObject(1, LocalDate.class),
                rs.getLong(2),
                rs.getLong(3),
                rs.getLong(4),
                rs.getLong(5)))
        .list();
  }

  /** End of the latest SUCCEEDED or PARTIAL window per job (what plan() is given). */
  Map<String, LocalDate> coveredThrough() {
    Map<String, LocalDate> out = new HashMap<>();
    jdbc.sql(
            """
            select job_name, max(window_to) from job_run
            where status in ('SUCCEEDED', 'PARTIAL') group by job_name
            """)
        .query((rs, n) -> out.put(rs.getString(1), rs.getObject(2, LocalDate.class)))
        .list();
    return out;
  }

  Map<String, LockRow> locks() {
    Map<String, LockRow> out = new HashMap<>();
    jdbc.sql("select job_name, locked_by, locked_until from job_lock")
        .query((rs, n) -> out.put(rs.getString(1), new LockRow(rs.getString(2), instant(rs, 3))))
        .list();
    return out;
  }

  /** Open requests in the order the backfill job works through them (ADR 0018, 0078). */
  List<BackfillRow> openBackfills(Instant since) {
    return backfills(
        "r.status = 'PENDING'",
        "(r.bar_interval = 'DAY') desc,"
            + " (r.bar_interval = 'DAY' and r.date_from = r.date_to) desc,"
            + " case when r.bar_interval = 'DAY' and r.date_from = r.date_to then r.date_to end desc,"
            + " r.id",
        Integer.MAX_VALUE,
        since);
  }

  /** The most recently finished or cancelled requests, newest first. */
  List<BackfillRow> recentBackfills(int limit, Instant since) {
    return backfills("r.status <> 'PENDING'", "r.id desc", limit, since);
  }

  /** Backfill items finished (done or failed) since {@code since}, across all requests. */
  long finishedSince(Instant since) {
    return jdbc.sql(
            """
            select count(*) from backfill_item
            where status in ('DONE', 'FAILED') and updated_at > :since
            """)
        .param("since", Timestamp.from(since))
        .query(Long.class)
        .single();
  }

  private List<BackfillRow> backfills(String where, String order, int limit, Instant since) {
    return jdbc.sql(
            """
            select r.id, r.source, r.bar_interval, r.date_from, r.date_to, r.series, r.status,
                   r.created_at, r.finished_at,
                   coalesce(c.pending, 0), coalesce(c.done, 0), coalesce(c.failed, 0),
                   coalesce(c.candles, 0), coalesce(c.recent, 0),
                   (select i2.last_error from backfill_item i2
                    where i2.request_id = r.id and i2.status <> 'DONE'
                      and i2.last_error is not null
                    order by i2.updated_at desc limit 1)
            from backfill_request r
            left join lateral (
              select count(*) filter (where i.status = 'PENDING') as pending,
                     count(*) filter (where i.status = 'DONE') as done,
                     count(*) filter (where i.status = 'FAILED') as failed,
                     sum(i.candles_stored) as candles,
                     count(*) filter (where i.status in ('DONE', 'FAILED')
                                        and i.updated_at > :since) as recent
              from backfill_item i where i.request_id = r.id) c on true
            where %s
            order by %s
            limit :limit
            """
                .formatted(where, order))
        .param("since", Timestamp.from(since))
        .param("limit", limit)
        .query((rs, n) ->
            new BackfillRow(
                rs.getLong(1),
                rs.getString(2),
                rs.getString(3),
                rs.getObject(4, LocalDate.class),
                rs.getObject(5, LocalDate.class),
                rs.getString(6),
                rs.getString(7),
                rs.getLong(10),
                rs.getLong(11),
                rs.getLong(12),
                rs.getLong(13),
                rs.getLong(14),
                rs.getString(15),
                instant(rs, 8),
                instant(rs, 9)))
        .list();
  }

  private static JobRun run(ResultSet rs, int n) throws SQLException {
    return new JobRun(
        rs.getLong(1),
        rs.getString(2),
        Trigger.valueOf(rs.getString(3)),
        rs.getObject(4, LocalDate.class),
        rs.getObject(5, LocalDate.class),
        Status.valueOf(rs.getString(6)),
        rs.getInt(7),
        rs.getInt(8),
        rs.getString(9),
        instant(rs, 10),
        instant(rs, 11));
  }

  private static Instant instant(ResultSet rs, int column) throws SQLException {
    Timestamp t = rs.getTimestamp(column);
    return t == null ? null : t.toInstant();
  }
}
