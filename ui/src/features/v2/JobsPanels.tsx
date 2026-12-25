import { JobSwitch, useJobHolds, type JobHold } from "./JobControls";
import { JobHistoryPanel, RunAgain, RunTable } from "./JobHistoryPanel";
import { Fragment, useState } from "react";
import { ChevronDown, ChevronRight } from "lucide-react";
import { useCancelExecution, useJobsDashboard, useRunJobNow } from "@/api/queries";
import type {
  ExecutionJobView,
  JobRunView,
  JobsDashboard,
  JobsProgress,
  ScheduledJobView,
} from "@/api/schemas";
import { STATUS_LABEL, statusWords, clip, duration, fmt, istWhen, relative, tone } from "./jobs-format";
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
      <span className={tone(run.status)}>{statusWords(run.status)}</span> · {istWhen(run.startedAt)} to{" "}
      {istWhen(run.finishedAt)} · {duration(run.seconds)} · {fmt(run.itemsOk)} ok
      {run.itemsFailed > 0 && <>, {fmt(run.itemsFailed)} failed</>} · window {run.windowFrom}
      {run.windowTo !== run.windowFrom && <> to {run.windowTo}</>} · {run.trigger.toLowerCase()}
    </>
  );
}

function History({ job }: { job: ScheduledJobView }) {
  if (job.history.length === 0) return <p className="jd-muted">No run recorded.</p>;
  return <RunTable runs={job.history} label={`Run history of ${job.name}`} />;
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
  holds,
}: {
  job: ScheduledJobView;
  open: boolean;
  onToggle: () => void;
  executionOn: boolean;
  holds: ReturnType<typeof useJobHolds>;
}) {
  const run = useRunJobNow();
  const [again, setAgain] = useState(false);
  const last = job.lastRun;
  const hold = holds.of(job.name);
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
        {!holds.missing && (
          <td>
            <JobSwitch name={job.name} hold={hold} ready={holds.ready} />
          </td>
        )}
        <td>
          <div className="jd-name">{job.name}</div>
          <div className="jd-muted jd-oneline" title={job.purpose ?? undefined}>
            {job.purpose ?? "No description."}
          </div>
        </td>
        <td>
          <span className={`jd-badge ${tone(job.status)}`}>{STATUS_LABEL[job.status]}</span>
          {job.progress.measurable && <MiniProgress p={job.progress} label={`Progress of ${job.name}`} />}
          {hold?.active && <div className="jd-warn jd-small">{holdWords(hold)}</div>}
          {failedBefore && job.status !== "FAILED" && (
            <div className="jd-error jd-small">error in recent runs</div>
          )}
        </td>
        <td>
          {job.schedule.words}
          <div className="jd-muted">
            {hold?.active && hold.untilTurnedOn ? (
              "not until turned on"
            ) : job.schedule.nextRun ? (
              <span title={istWhen(job.schedule.nextRun)}>next {upcoming(job.schedule.nextRun)}</span>
            ) : job.schedule.active ? (
              "—"
            ) : (
              "schedules off"
            )}
          </div>
        </td>
        <td className="jd-when">
          {last ? (
            <>
              <span title={istWhen(last.finishedAt ?? last.startedAt)}>
                {relative(last.finishedAt ?? last.startedAt)}
              </span>
              {last.status !== job.status && (
                <span className={tone(last.status)}> {statusWords(last.status).toLowerCase()}</span>
              )}
              <div className="jd-muted">took {duration(last.seconds)}</div>
            </>
          ) : (
            <span className="jd-muted">never</span>
          )}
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
          <button
            type="button"
            className="jd-btn jd-again"
            aria-expanded={again}
            aria-label={`Run again ${job.name}`}
            onClick={() => {
              setAgain(!again);
            }}
          >
            Run again
          </button>
          {run.isSuccess && <div className="jd-muted">Started</div>}
          {run.isError && <div className="jd-error">{run.error.message}</div>}
        </td>
      </tr>
      {again && (
        <tr className="jd-details-row">
          <td colSpan={holds.missing ? 6 : 7}>
            <RunAgain job={job.name} start={job.coveredThrough} />
          </td>
        </tr>
      )}
      {open && (
        <tr className="jd-details-row">
          <td colSpan={holds.missing ? 6 : 7}>
            <JobDetails job={job} />
          </td>
        </tr>
      )}
    </Fragment>
  );
}

const holdWords = (hold: JobHold) =>
  hold.untilTurnedOn ? "turned off" : `paused until ${hold.until ? istWhen(hold.until) : "later"}`;

function ScheduledJobs({
  jobs,
  executionOn,
  holds,
}: {
  jobs: ScheduledJobView[];
  executionOn: boolean;
  holds: ReturnType<typeof useJobHolds>;
}) {
  const [openName, setOpenName] = useState<string | null>(null);
  return (
    <div className="jd-scroll">
      <table className="jd-table jd-jobs" aria-label="Scheduled jobs">
        <thead>
          <tr>
            <th aria-label="Details" />
            {!holds.missing && <th>On</th>}
            <th>Job</th>
            <th>Status</th>
            <th>When (IST)</th>
            <th className="jd-when">Last run</th>
            <th />
          </tr>
        </thead>
        <tbody>
          {sortJobs(jobs).map((j) => (
            <JobRow
              key={j.name}
              executionOn={executionOn}
              holds={holds}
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
                    <span className={`jd-badge ${tone(e.status)}`}>{statusWords(e.status)}</span>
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

const PROBLEM = new Set(["FAILED", "STALE", "PARTIAL", "WAITING_ON_LOCK"]);
/** A problem now: an older failure that a later run made good is history, not something to act on. */
function needsAttention(j: ScheduledJobView) {
  const latest = j.history.find((r) => r.status !== "RUNNING") ?? j.lastRun;
  return PROBLEM.has(j.status) || !!j.owed.error || (!!latest && PROBLEM.has(latest.status));
}

function upcoming(time: string) {
  return Date.parse(time) < Date.now() ? "Update overdue" : relative(time);
}
/** Four answers at a glance: what runs now, what needs a look, what is next, how far the backfill is. */
function Summary({ d }: { d: JobsDashboard }) {
  const running = d.jobs.filter((j) => j.status === "RUNNING").map((j) => j.name);
  const runningExec = d.executions.filter((e) => ACTIVE_EXEC.has(e.status)).length;
  const problems = d.jobs.filter(needsAttention).map((j) => j.name);
  const next = d.jobs
    .filter((j) => j.schedule.nextRun)
    .sort((a, b) => (a.schedule.nextRun ?? "").localeCompare(b.schedule.nextRun ?? ""))[0];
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
    </div>
  );
}

/** The queue's own progress, above the list of requests under Data. */
export function BackfillQueue() {
  const q = useJobsDashboard();
  return (
    <div className="jd-overall">
      <b>Whole queue</b>
      {q.data ? (
        <ProgressView p={q.data.backfills.overall} label="Backfill queue" />
      ) : (
        <span className="jd-muted">{q.isError ? "Progress unavailable." : "Loading…"}</span>
      )}
    </div>
  );
}

const SHOWN = ["all", "look", "off"] as const;

/** Every job in one place (ADR 0080), each with its switch (ADR 0094). */
export function AllJobs() {
  const q = useJobsDashboard();
  const holds = useJobHolds();
  const [show, setShow] = useState<(typeof SHOWN)[number]>("all");
  const [term, setTerm] = useState("");
  const d = q.data;
  if (!d)
    return q.isError ? (
      <p className="jd-error">Jobs unavailable: {q.error.message}</p>
    ) : (
      <p className="jd-text">Loading jobs…</p>
    );
  const kinds = {
    all: d.jobs,
    look: d.jobs.filter(needsAttention),
    off: d.jobs.filter((j) => holds.of(j.name)?.active),
  };
  const words = { all: "All", look: "Needs a look", off: "Turned off or paused" };
  const jobs = kinds[show].filter((j) =>
    `${j.name} ${j.purpose ?? ""}`.toLowerCase().includes(term.trim().toLowerCase()),
  );
  return (
    <>
      {q.dataUpdatedAt - Date.parse(d.generatedAt) > 120000 && (
        <p className="jd-error">
          This list is over two minutes old. Refresh before acting on its times.{" "}
          <button type="button" onClick={() => void q.refetch()}>
            Refresh
          </button>
        </p>
      )}
      {!d.schedulesEnabled && (
        <p className="jd-warn">Schedules are off on this server, so no job starts by itself.</p>
      )}
      <Summary d={d} />
      <div className="jd-filters">
        <div className="jd-chips" role="group" aria-label="Which jobs">
          {SHOWN.filter((k) => k !== "off" || !holds.missing).map((k) => (
            <button
              key={k}
              type="button"
              className={show === k ? "jd-chip jd-chip-on" : "jd-chip"}
              aria-pressed={show === k}
              onClick={() => {
                setShow(k);
              }}
            >
              {words[k]} ({k === "off" && !holds.ready ? "…" : kinds[k].length})
            </button>
          ))}
        </div>
        <input
          type="search"
          aria-label="Find a job"
          placeholder="Find a job"
          value={term}
          onChange={(e) => {
            setTerm(e.target.value);
          }}
        />
        <span className="jd-muted">Updated {istWhen(d.generatedAt)}</span>
      </div>
      {holds.error && (
        <p role="alert" className="jd-error">
          The switches could not be read, so a job may be off without showing it here.
        </p>
      )}
      {jobs.length === 0 ? (
        <p className="jd-text">
          {term.trim() ? "No job matches." : show === "look" ? "No job has a problem now." : "No job is off."}
        </p>
      ) : (
        <ScheduledJobs jobs={jobs} executionOn={d.schedulesEnabled} holds={holds} />
      )}
      {d.notes.map((n) => (
        <p key={n} className="jd-muted">
          {n}
        </p>
      ))}
    </>
  );
}

export function PastRuns() {
  const q = useJobsDashboard();
  if (!q.data) return <p className="jd-text">{q.isError ? "Jobs unavailable." : "Loading jobs…"}</p>;
  return <JobHistoryPanel jobs={q.data.jobs.map((j) => j.name)} />;
}

export function LongRuns() {
  const q = useJobsDashboard();
  if (!q.data) return <p className="jd-text">{q.isError ? "Long runs unavailable." : "Loading…"}</p>;
  return <Executions items={q.data.executions} />;
}
