import { useState } from "react";
import { Cog } from "lucide-react";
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

function JobCard({ job }: { job: ScheduledJobView }) {
  const [open, setOpen] = useState(false);
  const run = useRunJobNow();
  const lastError = job.history.find((r) => r.status === "FAILED" || r.itemsFailed > 0);
  return (
    <article className="jd-card" aria-label={`Job ${job.name}`}>
      <div className="jd-card-head">
        <h3>{job.name}</h3>
        <span className={`jd-badge ${tone(job.status)}`}>{STATUS_LABEL[job.status]}</span>
      </div>
      <p className="jd-purpose">{job.purpose ?? "No description."}</p>
      {job.statusDetail && (
        <p className={job.status === "FAILED" ? "jd-error" : "jd-text"}>{job.statusDetail}</p>
      )}
      <dl className="jd-facts">
        <dt>Schedule</dt>
        <dd>
          {job.schedule.words}
          {job.schedule.cron && job.schedule.words !== "no schedule" && " IST"}
          {job.schedule.otherTriggers && <>, {job.schedule.otherTriggers}</>}
        </dd>
        <dt>Next run</dt>
        <dd>
          {job.schedule.nextRun ? (
            <>
              {istWhen(job.schedule.nextRun)} ({relative(job.schedule.nextRun)})
            </>
          ) : job.schedule.active ? (
            "—"
          ) : (
            "schedules off in this process"
          )}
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
          <ProgressView p={job.progress} label={`Progress of ${job.name}`} />
          {job.typicalSeconds !== null && (
            <div className="jd-muted">
              Usually takes {duration(job.typicalSeconds)} (median of the last {job.typicalSample} completed
              runs).
            </div>
          )}
        </dd>
        <dt>Last run</dt>
        <dd>{job.lastRun ? <RunSummary run={job.lastRun} /> : "none"}</dd>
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
      <div className="jd-actions">
        <button
          type="button"
          className="jd-btn"
          disabled={run.isPending || job.status === "RUNNING"}
          onClick={() => {
            run.mutate(job.name);
          }}
        >
          {run.isPending ? "Starting…" : "Run now"}
        </button>
        <button
          type="button"
          className="jd-btn"
          aria-expanded={open}
          onClick={() => {
            setOpen(!open);
          }}
        >
          {open ? "Hide history" : `History (${job.history.length})`}
        </button>
        {run.isSuccess && <span className="jd-muted">Started; refreshing.</span>}
        {run.isError && <span className="jd-error">{run.error.message}</span>}
      </div>
      {open && (
        <div className="jd-section">
          <History job={job} />
        </div>
      )}
    </article>
  );
}

function Executions({ items }: { items: ExecutionJobView[] }) {
  const cancel = useCancelExecution();
  if (items.length === 0) {
    return <p className="jd-text">No execution job yet (strategy validation and other long runs).</p>;
  }
  return (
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
          {items.map((e) => (
            <tr key={e.id}>
              <td>
                {e.displayName}
                <div className="jd-muted">{e.type}</div>
              </td>
              <td className={tone(e.status)}>{e.status}</td>
              <td>
                {e.stageNumber !== null ? `${e.stageNumber} of ${e.stageCount}: ${e.stageName ?? ""}` : "—"}
                {e.message && <div className="jd-muted">{clip(e.message, 80)}</div>}
              </td>
              <td style={{ minWidth: 200 }}>
                <ProgressView p={e.stageProgress} label={`Progress of ${e.displayName}`} />
                {e.error && (
                  <div className="jd-error" title={e.error}>
                    {clip(e.error)}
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
      {cancel.isError && <p className="jd-error">{cancel.error.message}</p>}
    </div>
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
      <td className={tone(b.status)}>{b.status}</td>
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
      <ProgressView p={data.overall} label="Backfill queue" />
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
              className="jd-btn"
              onClick={() => {
                setAll(!all);
              }}
            >
              {all ? "Show the first 5" : `Show all ${data.open.length} open requests`}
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

/** Every job in one place (ADR 0080), from GET /api/v1/jobs/dashboard. Display only. */
export function JobsDashboardPanel() {
  const q = useJobsDashboard();
  const d = q.data;
  const counts = new Map<string, number>();
  d?.jobs.forEach((j) => counts.set(j.status, (counts.get(j.status) ?? 0) + 1));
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
            {[...counts.entries()].map(([s, n]) => (
              <span key={s} className={`jd-badge ${tone(s)}`}>
                {n} {STATUS_LABEL[s as keyof typeof STATUS_LABEL].toUpperCase()}
              </span>
            ))}
            <span className="jd-muted">Updated {istWhen(d.generatedAt)}</span>
          </div>
        )}
      </div>
      {q.isPending && <p className="jd-text">Loading jobs…</p>}
      {q.isError && <p className="jd-error">Jobs dashboard unavailable: {q.error.message}</p>}
      {d && (
        <>
          <div className="jd-grid">
            {d.jobs.map((j) => (
              <JobCard key={j.name} job={j} />
            ))}
          </div>
          <article className="jd-card jd-section" aria-label="History backfill">
            <b>History backfill</b>
            <Backfills data={d.backfills} />
          </article>
          <article className="jd-card jd-section" aria-label="Execution jobs panel">
            <b>Execution jobs</b>
            <Executions items={d.executions} />
          </article>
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
