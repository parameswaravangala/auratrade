import { JobControls } from "./JobControls";
import { Fragment, useState } from "react";
import { ChevronDown, ChevronRight, Cog } from "lucide-react";
import { useCancelBackfillRequest, useCancelExecution, useJobsDashboard, useRunJobNow } from "@/api/queries";
import type {
  BackfillView,
  ExecutionJobView,
  JobRunView,
  JobsDashboard,
  JobsProgress,
  ScheduledJobView,
} from "@/api/schemas";
import { INTERVAL_LABEL, STATUS_LABEL, clip, duration, fmt, istWhen, relative, tone } from "./jobs-format";
import "./jobs-dashboard.css";

function Bar({ percent, label }: { percent: number; label: string }) {
  return (
    <div
      className="jd-bar"
      role="progressbar"
      aria-label={label}
      aria-valuemin={0}
      aria-valuemax={100}
      aria-valuenow={Math.round(percent)}
    >
      <div style={{ width: `${Math.min(100, Math.max(0, percent))}%` }} />
    </div>
  );
}

/** Progress as the backend measured it, or why it cannot be measured. Never a made-up number. */
function ProgressView({ p, label }: { p: JobsProgress; label: string }) {
  if (!p.measurable || p.percent === null) {
    return <span className="jd-muted">Not measurable. {p.basis}</span>;
  }
  return (
    <div>
      <Bar percent={p.percent} label={label} />
      <span>
        {p.percent.toFixed(1)}%{" "}
        {p.done !== null && p.total !== null && (
          <>
            · {fmt(p.done)} of {fmt(p.total)} {p.unit}
          </>
        )}
        {p.perHour !== null && <> · {fmt(Math.round(p.perHour))} an hour</>}
        {" · "}
        {p.estimatedFinish ? (
          <>
            finish about {istWhen(p.estimatedFinish)} ({relative(p.estimatedFinish)})
          </>
        ) : (
          "no estimate"
        )}
      </span>
      {p.basis && <div className="jd-muted">{p.basis}</div>}
    </div>
  );
}

/** One line for a table cell: a bar and the percent, or a dash when progress is not measured. */
function MiniProgress({ p, label }: { p: JobsProgress; label: string }) {
  if (!p.measurable || p.percent === null) return <span className="jd-muted">—</span>;
  return (
    <div className="jd-mini">
      <Bar percent={p.percent} label={label} />
      <span>
        {p.percent.toFixed(1)}%
        {p.estimatedFinish && <span className="jd-muted"> · done {relative(p.estimatedFinish)}</span>}
      </span>
    </div>
  );
}

/** Durations of finished runs, oldest first; failed runs in red. */
function Sparkline({ job }: { job: ScheduledJobView }) {
  const points = job.durations;
  if (points.length < 2) return <span className="jd-muted">Not enough runs yet.</span>;
  const max = Math.max(...points.map((p) => p.seconds), 1);
  const w = 160,
    h = 28,
    gap = 2;
  const bw = (w - gap * (points.length - 1)) / points.length;
  return (
    <svg
      className="jd-spark"
      width={w}
      height={h}
      role="img"
      aria-label={`Durations of the last ${points.length} runs of ${job.name}`}
    >
      {points.map((p, i) => {
        const bh = Math.max(2, (p.seconds / max) * h);
        return (
          <rect
            key={`${p.startedAt}-${i}`}
            x={i * (bw + gap)}
            y={h - bh}
            width={bw}
            height={bh}
            rx={1}
            fill={p.status === "FAILED" ? "#ff9ca6" : p.status === "PARTIAL" ? "#ffd58a" : "#65d8cb"}
          >
            <title>{`${istWhen(p.startedAt)}: ${duration(p.seconds)} (${p.status})`}</title>
          </rect>
        );
      })}
    </svg>
  );
}

function RunSummary({ run }: { run: JobRunView }) {
  return (
    <>
      <span className={tone(run.status)}>{run.status}</span> · {istWhen(run.startedAt)} to{" "}
      {istWhen(run.finishedAt)} · {duration(run.seconds)} · {fmt(run.itemsOk)} ok
      {run.itemsFailed > 0 && <>, {fmt(run.itemsFailed)} failed</>} · window {run.windowFrom}
      {run.windowTo !== run.windowFrom && <> to {run.windowTo}</>} · {run.trigger.toLowerCase()}
    </>
  );
}

function History({ job }: { job: ScheduledJobView }) {
  if (job.history.length === 0) return <p className="jd-muted">No run recorded.</p>;
  return (
    <div className="jd-scroll">
      <table className="jd-table" aria-label={`Run history of ${job.name}`}>
        <thead>
          <tr>
            <th>Started</th>
            <th>Outcome</th>
            <th>Took</th>
            <th>Window</th>
            <th>Items</th>
            <th>Detail</th>
          </tr>
        </thead>
        <tbody>
          {job.history.map((r) => (
            <tr key={r.id}>
              <td>
                {istWhen(r.startedAt)}
                <div className="jd-muted">{r.trigger.toLowerCase()}</div>
              </td>
              <td className={tone(r.status)}>{r.status}</td>
              <td>{duration(r.seconds)}</td>
              <td>
                {r.windowFrom}
                {r.windowTo !== r.windowFrom && <> to {r.windowTo}</>}
              </td>
              <td>
                {fmt(r.itemsOk)} ok{r.itemsFailed > 0 && <>, {fmt(r.itemsFailed)} failed</>}
              </td>
              <td className="jd-detail" title={r.detail ?? undefined}>
                {r.detail ? clip(r.detail) : "—"}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

const lastErrorOf = (job: ScheduledJobView) =>
  job.history.find((r) => r.status === "FAILED" || r.itemsFailed > 0);

/** Everything the backend knows about one job, shown under its row when opened. */
function JobDetails({ job }: { job: ScheduledJobView }) {
  const lastError = lastErrorOf(job);
  return (
    <div className="jd-details" role="region" aria-label={`Details of ${job.name}`}>
      <div className="jd-details-cols">
        <dl className="jd-facts">
          <dt>What it does</dt>
          <dd>{job.purpose ?? "No description."}</dd>
          {job.statusDetail && (
            <>
              <dt>Status</dt>
              <dd className={job.status === "FAILED" ? "jd-error" : undefined}>{job.statusDetail}</dd>
            </>
          )}
          <dt>Schedule</dt>
          <dd>
            {job.schedule.words}
            {job.schedule.cron && job.schedule.words !== "no schedule" && " IST"}
            {job.schedule.otherTriggers && <>, {job.schedule.otherTriggers}</>}
          </dd>
          {job.running && (
            <>
              <dt>Running</dt>
              <dd>
                since {istWhen(job.running.startedAt)} ({duration(job.running.seconds)}) · window{" "}
                {job.running.windowFrom}
                {job.running.windowTo !== job.running.windowFrom && <> to {job.running.windowTo}</>}
              </dd>
            </>
          )}
          <dt>Progress</dt>
          <dd>
            <ProgressView p={job.progress} label={`Progress of ${job.name} (detail)`} />
            {job.typicalSeconds !== null && (
              <div className="jd-muted">
                Usually takes {duration(job.typicalSeconds)} (median of the last {job.typicalSample} completed
                runs).
              </div>
            )}
          </dd>
          <dt>Last run</dt>
          <dd>{job.lastRun ? <RunSummary run={job.lastRun} /> : "none"}</dd>
        </dl>
        <dl className="jd-facts">
          <dt>Last error</dt>
          <dd className={lastError ? "jd-error" : undefined} title={lastError?.detail ?? undefined}>
            {lastError ? (
              <>
                {istWhen(lastError.startedAt)}:{" "}
                {lastError.detail ? clip(lastError.detail, 220) : lastError.status}
              </>
            ) : (
              "none in the last runs"
            )}
          </dd>
          <dt>Catch-up owed</dt>
          <dd className={job.owed.error ? "jd-error" : undefined}>
            {job.owed.error
              ? `cannot plan: ${job.owed.error}`
              : job.owed.due
                ? `${job.owed.from}${job.owed.to !== job.owed.from ? ` to ${job.owed.to}` : ""}${job.owed.note ? ` (${job.owed.note})` : ""}`
                : "nothing owed"}
          </dd>
          <dt>Covered through</dt>
          <dd>{job.coveredThrough ?? "—"}</dd>
          <dt>Lock</dt>
          <dd>
            {job.lock?.held
              ? `held by ${job.lock.thisProcess ? "this process" : job.lock.holder} until ${istWhen(job.lock.leaseUntil)}`
              : "free"}
          </dd>
          {job.lastTrigger && (
            <>
              <dt>Last trigger</dt>
              <dd>
                {job.lastTrigger.trigger.toLowerCase()} at {istWhen(job.lastTrigger.at)}:{" "}
                {job.lastTrigger.message ?? job.lastTrigger.result.toLowerCase()}
              </dd>
            </>
          )}
          <dt>Durations</dt>
          <dd>
            <Sparkline job={job} />
          </dd>
        </dl>
      </div>
      <b className="jd-subhead">Run history ({job.history.length})</b>
      <History job={job} />
    </div>
  );
}

/** Running first, then problems, then the rest by next run. */
const RANK: Record<string, number> = { RUNNING: 0, FAILED: 1, STALE: 1, PARTIAL: 2, WAITING_ON_LOCK: 2 };
function sortJobs(jobs: ScheduledJobView[]): ScheduledJobView[] {
  return [...jobs].sort((a, b) => {
    const r = (RANK[a.status] ?? 3) - (RANK[b.status] ?? 3);
    if (r !== 0) return r;
    const na = a.schedule.nextRun ?? "9999",
      nb = b.schedule.nextRun ?? "9999";
    return na === nb ? a.name.localeCompare(b.name) : na.localeCompare(nb);
  });
}

function JobRow({
  job,
  open,
  onToggle,
  executionOn,
}: {
  job: ScheduledJobView;
  open: boolean;
  onToggle: () => void;
  executionOn: boolean;
}) {
  const run = useRunJobNow();
  const last = job.lastRun;
  const failedBefore = !!lastErrorOf(job) || !!job.owed.error;
  return (
    <Fragment>
      <tr aria-label={`Job ${job.name}`} className={open ? "jd-row jd-row-open" : "jd-row"}>
        <td>
          <button
            type="button"
            className="jd-expand"
            aria-expanded={open}
            aria-label={`${open ? "Hide" : "Show"} details of ${job.name}`}
            onClick={onToggle}
          >
            {open ? <ChevronDown size={14} /> : <ChevronRight size={14} />}
          </button>
        </td>
        <td>
          <div className="jd-name">{job.name}</div>
          <div className="jd-muted jd-oneline" title={job.purpose ?? undefined}>
            {job.purpose ?? "No description."}
          </div>
        </td>
        <td>
          <span className={`jd-badge ${tone(job.status)}`}>{STATUS_LABEL[job.status]}</span>
          {failedBefore && job.status !== "FAILED" && (
            <div className="jd-error jd-small">error in recent runs</div>
          )}
        </td>
        <td>{job.schedule.words}</td>
        <td>
          {job.schedule.nextRun ? (
            <>
              {upcoming(job.schedule.nextRun)}
              <div className="jd-muted">{istWhen(job.schedule.nextRun)}</div>
            </>
          ) : (
            <span className="jd-muted">{job.schedule.active ? "—" : "schedules off"}</span>
          )}
        </td>
        <td>
          {last ? (
            <>
              <span className={tone(last.status)}>
                {last.status in STATUS_LABEL
                  ? STATUS_LABEL[last.status as keyof typeof STATUS_LABEL]
                  : last.status}
              </span>{" "}
              {relative(last.finishedAt ?? last.startedAt)}
              <div className="jd-muted">took {duration(last.seconds)}</div>
            </>
          ) : (
            <span className="jd-muted">never</span>
          )}
        </td>
        <td style={{ minWidth: 140 }}>
          <MiniProgress p={job.progress} label={`Progress of ${job.name}`} />
        </td>
        <td>
          <button
            type="button"
            className="jd-btn"
            disabled={run.isPending || job.status === "RUNNING" || !executionOn}
            title={
              executionOn
                ? undefined
                : "Job execution is disabled in this process (auratrade.jobs.enabled is false)"
            }
            onClick={() => {
              run.mutate(job.name);
            }}
          >
            {run.isPending ? "Starting…" : "Run now"}
          </button>
          {run.isSuccess && <div className="jd-muted">Started</div>}
          {run.isError && <div className="jd-error">{run.error.message}</div>}
        </td>
      </tr>
      {open && (
        <tr className="jd-details-row">
          <td colSpan={8}>
            <JobDetails job={job} />
          </td>
        </tr>
      )}
    </Fragment>
  );
}

function ScheduledJobs({ jobs, executionOn }: { jobs: ScheduledJobView[]; executionOn: boolean }) {
  const [openName, setOpenName] = useState<string | null>(null);
  return (
    <div className="jd-scroll">
      <table className="jd-table jd-jobs" aria-label="Scheduled jobs">
        <thead>
          <tr>
            <th aria-label="Details" />
            <th>Job</th>
            <th>Status</th>
            <th>Schedule (IST)</th>
            <th>Next run</th>
            <th>Last run</th>
            <th>Progress</th>
            <th />
          </tr>
        </thead>
        <tbody>
          {sortJobs(jobs).map((j) => (
            <JobRow
              key={j.name}
              executionOn={executionOn}
              job={j}
              open={openName === j.name}
              onToggle={() => {
                setOpenName(openName === j.name ? null : j.name);
              }}
            />
          ))}
        </tbody>
      </table>
    </div>
  );
}

const ACTIVE_EXEC = new Set(["QUEUED", "RUNNING"]);
const EXEC_SHOWN = 10;

function Executions({ items }: { items: ExecutionJobView[] }) {
  const cancel = useCancelExecution();
  const [filter, setFilter] = useState<"active" | "problems" | "all">(
    items.some((e) => ACTIVE_EXEC.has(e.status)) ? "active" : "all",
  );
  const [more, setMore] = useState(false);
  if (items.length === 0) {
    return <p className="jd-text">No execution job yet (strategy validation and other long runs).</p>;
  }
  const filtered = items.filter((e) =>
    filter === "active"
      ? ACTIVE_EXEC.has(e.status)
      : filter === "problems"
        ? e.status === "FAILED" || e.status === "CANCELLED"
        : true,
  );
  const shown = more ? filtered : filtered.slice(0, EXEC_SHOWN);
  const count = (f: typeof filter) =>
    items.filter((e) =>
      f === "active"
        ? ACTIVE_EXEC.has(e.status)
        : f === "problems"
          ? e.status === "FAILED" || e.status === "CANCELLED"
          : true,
    ).length;
  return (
    <>
      <div className="jd-filters" role="group" aria-label="Filter execution jobs">
        {(["active", "problems", "all"] as const).map((f) => (
          <button
            key={f}
            type="button"
            className={filter === f ? "jd-chip jd-chip-on" : "jd-chip"}
            aria-pressed={filter === f}
            onClick={() => {
              setFilter(f);
              setMore(false);
            }}
          >
            {f === "active" ? "Running" : f === "problems" ? "Failed or cancelled" : "All"} ({count(f)})
          </button>
        ))}
      </div>
      {filtered.length === 0 ? (
        <p className="jd-text">Nothing here.</p>
      ) : (
        <div className="jd-scroll">
          <table className="jd-table" aria-label="Execution jobs">
            <thead>
              <tr>
                <th>Job</th>
                <th>Status</th>
                <th>Stage</th>
                <th>Progress</th>
                <th>Started</th>
                <th>Took</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {shown.map((e) => (
                <tr key={e.id}>
                  <td>
                    {e.displayName}
                    <div className="jd-muted">{e.type}</div>
                  </td>
                  <td>
                    <span className={`jd-badge ${tone(e.status)}`}>{e.status}</span>
                  </td>
                  <td>
                    {e.stageNumber !== null
                      ? `${e.stageNumber} of ${e.stageCount}: ${e.stageName ?? ""}`
                      : "—"}
                    {e.message && <div className="jd-muted">{clip(e.message, 80)}</div>}
                  </td>
                  <td style={{ minWidth: 180 }}>
                    {ACTIVE_EXEC.has(e.status) ? (
                      <ProgressView p={e.stageProgress} label={`Progress of ${e.displayName}`} />
                    ) : (
                      <span className="jd-muted">finished</span>
                    )}
                    {e.error && (
                      <div className="jd-error" title={e.error}>
                        {clip(e.error, 100)}
                      </div>
                    )}
                  </td>
                  <td>{istWhen(e.startedAt ?? e.createdAt)}</td>
                  <td>{duration(e.seconds)}</td>
                  <td>
                    {e.cancellable && (
                      <button
                        type="button"
                        className="jd-btn jd-btn-danger"
                        disabled={cancel.isPending}
                        onClick={() => {
                          cancel.mutate(e.id);
                        }}
                      >
                        Cancel
                      </button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          {filtered.length > EXEC_SHOWN && (
            <button
              type="button"
              className="jd-btn jd-more"
              onClick={() => {
                setMore(!more);
              }}
            >
              {more ? `Show the first ${EXEC_SHOWN}` : `Show all ${filtered.length}`}
            </button>
          )}
        </div>
      )}
      {cancel.isError && <p className="jd-error">{cancel.error.message}</p>}
    </>
  );
}

function BackfillRow({ b, onCancel, busy }: { b: BackfillView; onCancel?: () => void; busy: boolean }) {
  return (
    <tr>
      <td>
        #{b.id}
        {b.queuePosition !== null && <div className="jd-muted">{`#${b.queuePosition} in queue`}</div>}
      </td>
      <td>
        {INTERVAL_LABEL[b.interval] ?? b.interval}
        <div className="jd-muted">
          {b.from} to {b.to} · {b.series}
        </div>
      </td>
      <td>
        <span className={`jd-badge ${tone(b.status)}`}>{b.status}</span>
      </td>
      <td style={{ minWidth: 150 }}>
        <Bar percent={b.percent} label={`Backfill ${b.id}`} />
        {b.percent.toFixed(1)}% · {fmt(b.done)} done, {fmt(b.failed)} failed, {fmt(b.pending)} pending
        <div className="jd-muted">
          {fmt(b.candlesStored)} bars · {fmt(b.finishedLastHour)} items in the last hour
        </div>
      </td>
      <td>
        {b.finishedAt
          ? `finished ${istWhen(b.finishedAt)}`
          : b.estimatedFinish
            ? `about ${istWhen(b.estimatedFinish)}`
            : "no estimate"}
      </td>
      <td className="jd-detail" title={b.lastError ?? undefined}>
        {b.lastError ? <span className="jd-error">{clip(b.lastError, 120)}</span> : "—"}
      </td>
      <td>
        {onCancel && (
          <button type="button" className="jd-btn jd-btn-danger" disabled={busy} onClick={onCancel}>
            Cancel
          </button>
        )}
      </td>
    </tr>
  );
}

const OPEN_SHOWN = 5;

function Backfills({ data }: { data: JobsDashboard["backfills"] }) {
  const cancel = useCancelBackfillRequest();
  const [all, setAll] = useState(false);
  const shown = all ? data.open : data.open.slice(0, OPEN_SHOWN);
  const head = (
    <thead>
      <tr>
        <th>Request</th>
        <th>Bars</th>
        <th>Status</th>
        <th>Items</th>
        <th>Finish</th>
        <th>Last error</th>
        <th />
      </tr>
    </thead>
  );
  return (
    <>
      <div className="jd-overall">
        <b>Whole queue</b>
        <ProgressView p={data.overall} label="Backfill queue" />
      </div>
      {data.open.length > 0 && (
        <div className="jd-scroll jd-section">
          <table className="jd-table" aria-label="Open backfills">
            {head}
            <tbody>
              {shown.map((b) => (
                <BackfillRow
                  key={b.id}
                  b={b}
                  busy={cancel.isPending}
                  onCancel={() => {
                    if (window.confirm(`Cancel backfill #${b.id}? Items not done yet are skipped.`)) {
                      cancel.mutate(b.id);
                    }
                  }}
                />
              ))}
            </tbody>
          </table>
          {data.open.length > OPEN_SHOWN && (
            <button
              type="button"
              className="jd-btn jd-more"
              onClick={() => {
                setAll(!all);
              }}
            >
              {all ? `Show the first ${OPEN_SHOWN}` : `Show all ${data.open.length} open requests`}
            </button>
          )}
        </div>
      )}
      {cancel.isError && <p className="jd-error">{cancel.error.message}</p>}
      {data.recent.length > 0 && (
        <details className="jd-section">
          <summary className="jd-text">Recently finished ({data.recent.length})</summary>
          <div className="jd-scroll">
            <table className="jd-table" aria-label="Finished backfills">
              {head}
              <tbody>
                {data.recent.map((b) => (
                  <BackfillRow key={b.id} b={b} busy={false} />
                ))}
              </tbody>
            </table>
          </div>
        </details>
      )}
    </>
  );
}

const PROBLEM = new Set(["FAILED", "STALE", "PARTIAL", "WAITING_ON_LOCK"]);
function needsAttention(j: ScheduledJobView) {
  return PROBLEM.has(j.status) || !!j.owed.error || !!lastErrorOf(j) || j.history[0]?.status === "PARTIAL";
}

/** Four answers at a glance: what runs now, what needs a look, what is next, how far the backfill is. */
function upcoming(time: string) {
  return Date.parse(time) < Date.now() ? "Update overdue" : relative(time);
}
function Summary({ d }: { d: JobsDashboard }) {
  const running = d.jobs.filter((j) => j.status === "RUNNING").map((j) => j.name);
  const runningExec = d.executions.filter((e) => ACTIVE_EXEC.has(e.status)).length;
  const problems = d.jobs.filter(needsAttention).map((j) => j.name);
  const next = d.jobs
    .filter((j) => j.schedule.nextRun)
    .sort((a, b) => (a.schedule.nextRun ?? "").localeCompare(b.schedule.nextRun ?? ""))[0];
  const o = d.backfills.overall;
  return (
    <div className="jd-summary" role="group" aria-label="Jobs summary">
      <div className="jd-tile">
        <span className="jd-tile-label">Running now</span>
        <span className="jd-tile-value jd-run">{running.length + runningExec}</span>
        <span className="jd-muted">
          {running.length + runningExec === 0
            ? "nothing"
            : [
                ...running,
                ...(runningExec > 0 ? [`${runningExec} long run${runningExec === 1 ? "" : "s"}`] : []),
              ].join(", ")}
        </span>
      </div>
      <div className="jd-tile">
        <span className="jd-tile-label">Needs a look</span>
        <span className={`jd-tile-value ${problems.length > 0 ? "jd-bad" : "jd-ok"}`}>{problems.length}</span>
        <span className="jd-muted">
          {problems.length === 0
            ? d.schedulesEnabled
              ? "No recent problems reported"
              : "Schedules off · no recent problems reported"
            : problems.join(", ")}
        </span>
      </div>
      <div className="jd-tile">
        <span className="jd-tile-label">Next scheduled</span>
        {next?.schedule.nextRun ? (
          <>
            <span className="jd-tile-value">{upcoming(next.schedule.nextRun)}</span>
            <span className="jd-muted">
              {next.name} at {istWhen(next.schedule.nextRun)}
            </span>
          </>
        ) : (
          <>
            <span className="jd-tile-value jd-off">—</span>
            <span className="jd-muted">schedules are off in this process</span>
          </>
        )}
      </div>
      <div className="jd-tile">
        <span className="jd-tile-label">History backfill</span>
        {o.measurable && o.percent !== null ? (
          <>
            <span className="jd-tile-value">{o.percent.toFixed(1)}%</span>
            <span className="jd-muted">
              {d.backfills.open.length} open
              {o.estimatedFinish && <> · done {relative(o.estimatedFinish)}</>}
            </span>
          </>
        ) : (
          <>
            <span className="jd-tile-value jd-off">—</span>
            <span className="jd-muted">
              {d.backfills.open.length === 0 ? "no open request" : "not measurable"}
            </span>
          </>
        )}
      </div>
    </div>
  );
}

type Tab = "scheduled" | "backfills" | "executions";

/** Every job in one place (ADR 0080), from GET /api/v1/jobs/dashboard. Display only. */
export function JobsDashboardPanel() {
  const q = useJobsDashboard();
  const d = q.data;
  const [tab, setTab] = useState<Tab>("scheduled");
  const tabs: { id: Tab; label: string }[] = d
    ? [
        { id: "scheduled", label: `Scheduled jobs (${d.jobs.length})` },
        { id: "backfills", label: `History backfill (${d.backfills.open.length} open)` },
        {
          id: "executions",
          label: `Long runs (${d.executions.filter((e) => ACTIVE_EXEC.has(e.status)).length} running)`,
        },
      ]
    : [];
  return (
    <section className="jd" aria-label="Jobs dashboard">
      <div className="jd-head">
        <h2>
          <Cog size={16} style={{ display: "inline", verticalAlign: "middle", marginRight: 8 }} />
          Jobs
        </h2>
        {d && (
          <div className="jd-chips">
            <span className={`jd-badge ${d.schedulesEnabled ? "jd-ok" : "jd-off"}`}>
              {d.schedulesEnabled ? "SCHEDULES ON" : "SCHEDULES OFF"}
            </span>
            <span className="jd-muted">Updated {istWhen(d.generatedAt)}</span>
          </div>
        )}
      </div>
      {q.isPending && <p className="jd-text">Loading jobs…</p>}
      {q.isError && <p className="jd-error">Jobs dashboard unavailable: {q.error.message}</p>}
      {d && (
        <>
          {q.dataUpdatedAt - Date.parse(d.generatedAt) > 120000 && (
            <p className="jd-error">
              Job snapshot is over two minutes old. Refresh before acting on its timing estimates.{" "}
              <button type="button" onClick={() => void q.refetch()}>
                Refresh snapshot
              </button>
            </p>
          )}
          <Summary d={d} />
          <JobControls jobs={d.jobs} issues={d.jobs.filter(needsAttention)} />
          <div className="jd-tabs" role="tablist" aria-label="Job kinds">
            {tabs.map((t) => (
              <button
                key={t.id}
                type="button"
                role="tab"
                aria-selected={tab === t.id}
                className={tab === t.id ? "jd-tab jd-tab-on" : "jd-tab"}
                onClick={() => {
                  setTab(t.id);
                }}
              >
                {t.label}
              </button>
            ))}
          </div>
          <div className="jd-card" role="tabpanel" aria-label={tabs.find((t) => t.id === tab)?.label}>
            {tab === "scheduled" && <ScheduledJobs jobs={d.jobs} executionOn={d.schedulesEnabled} />}
            {tab === "backfills" && <Backfills data={d.backfills} />}
            {tab === "executions" && <Executions items={d.executions} />}
          </div>
          {d.notes.map((n) => (
            <p key={n} className="jd-muted">
              {n}
            </p>
          ))}
        </>
      )}
    </section>
  );
}
