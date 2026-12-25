import { useState } from "react";
import { useJobHistory, useRerunJob } from "@/api/queries";
import type { JobHistory, JobRunView } from "@/api/schemas";
import { addDays, daysBetween, istDate } from "@/lib/time";
import { AuditTable } from "./AuditTable";
import { clip, duration, fmt, istWhen, statusWords, tone } from "./jobs-format";

const PAGE = 100;
const PERIODS = [
  { label: "Today", days: 1 },
  { label: "7 days", days: 7 },
  { label: "30 days", days: 30 },
  { label: "90 days", days: 90 },
];
const OUTCOMES = [
  { value: "", label: "Every outcome" },
  { value: "SUCCEEDED", label: "Succeeded" },
  { value: "PARTIAL", label: "Partial" },
  { value: "FAILED", label: "Failed" },
];
const dayName = (day: string) =>
  new Date(`${day}T00:00:00Z`).toLocaleDateString("en-IN", {
    weekday: "short",
    day: "numeric",
    month: "short",
    timeZone: "UTC",
  });

export function RunTable({ runs, label }: { runs: JobRunView[]; label: string }) {
  return (
    <div className="jd-scroll">
      <table className="jd-table" aria-label={label}>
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
          {runs.map((r) => (
            <tr key={r.id}>
              <td>
                {istWhen(r.startedAt)}
                <div className="jd-muted">{r.trigger.toLowerCase()}</div>
              </td>
              <td className={tone(r.status)}>{statusWords(r.status)}</td>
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

/** What one job did in a chosen period: totals, each day, every run, and who ran or paused it. */
export function JobHistoryPanel({ jobs }: { jobs: string[] }) {
  const today = istDate(new Date());
  const [job, setJob] = useState(jobs[0] ?? "");
  const [from, setFrom] = useState(addDays(today, -6));
  const [to, setTo] = useState(today);
  const [outcome, setOutcome] = useState("");
  const [limit, setLimit] = useState(PAGE);
  const q = useJobHistory({ job, from, to, outcome, limit });
  const period = (f: string, t: string) => {
    setFrom(f);
    setTo(t);
    setLimit(PAGE);
  };
  return (
    <section aria-label="Job history">
      <div className="jd-filters">
        <label>
          Job
          <select
            value={job}
            onChange={(e) => {
              setJob(e.target.value);
              setLimit(PAGE);
            }}
          >
            {jobs.map((j) => (
              <option key={j}>{j}</option>
            ))}
          </select>
        </label>
        <div className="jd-chips" role="group" aria-label="Period">
          {PERIODS.map((p) => {
            const start = addDays(today, 1 - p.days);
            const on = from === start && to === today;
            return (
              <button
                key={p.label}
                type="button"
                aria-pressed={on}
                className={on ? "jd-chip jd-chip-on" : "jd-chip"}
                onClick={() => {
                  period(start, today);
                }}
              >
                {p.label}
              </button>
            );
          })}
        </div>
        <label>
          From
          <input
            type="date"
            value={from}
            max={today}
            onChange={(e) => {
              period(e.target.value, to);
            }}
          />
        </label>
        <label>
          To
          <input
            type="date"
            value={to}
            max={today}
            onChange={(e) => {
              period(from, e.target.value);
            }}
          />
        </label>
        <label>
          Outcome
          <select
            value={outcome}
            onChange={(e) => {
              setOutcome(e.target.value);
              setLimit(PAGE);
            }}
          >
            {OUTCOMES.map((o) => (
              <option key={o.value} value={o.value}>
                {o.label}
              </option>
            ))}
          </select>
        </label>
      </div>
      {from > to && <p className="jd-error">The period ends before it starts.</p>}
      {q.isLoading && <p className="jd-text">Loading the history…</p>}
      {q.isError && <p className="jd-error">The history could not be loaded: {q.error.message}</p>}
      {q.data && from <= to && (
        <Rerun key={`${job} ${from} ${to}`} job={job} from={from} to={to} option={q.data.rerun} />
      )}
      {q.data && from <= to && (
        <Result
          data={q.data}
          more={() => {
            setLimit((n) => Math.min(n + PAGE, 1000));
          }}
          full={limit >= 1000}
        />
      )}
    </section>
  );
}

const longDay = (day: string) =>
  new Date(`${day}T00:00:00Z`).toLocaleDateString("en-IN", {
    day: "numeric",
    month: "short",
    year: "numeric",
    timeZone: "UTC",
  });

/** Run again for past dates, opened beside a job: its own dates, or why this job has none. */
export function RunAgain({ job, start }: { job: string; start: string | null }) {
  const yesterday = addDays(istDate(new Date()), -1);
  const first = start && start < yesterday ? start : yesterday;
  const [from, setFrom] = useState(first);
  const [to, setTo] = useState(first);
  const q = useJobHistory({ job, from: first, to: first, outcome: "", limit: 1 });
  if (q.isError) return <p className="jd-error">Not available now: {q.error.message}</p>;
  if (!q.data) return <p className="jd-text">Checking which dates are possible…</p>;
  const option = q.data.rerun;
  return (
    <section aria-label={`Run ${job} for past dates`}>
      {option.possible && (
        <>
          <p className="jd-text">{option.note}</p>
          <div className="jd-filters">
            <label>
              First date
              <input
                type="date"
                value={from}
                max={yesterday}
                onChange={(e) => {
                  setFrom(e.target.value);
                }}
              />
            </label>
            <label>
              Last date
              <input
                type="date"
                value={to}
                max={yesterday}
                onChange={(e) => {
                  setTo(e.target.value);
                }}
              />
            </label>
          </div>
        </>
      )}
      {option.possible && !(from && to) ? (
        <p className="jd-muted">Choose both dates.</p>
      ) : from > to ? (
        <p className="jd-error">The last date is before the first.</p>
      ) : (
        <Rerun key={`${from} ${to}`} job={job} from={from} to={to} option={option} />
      )}
    </section>
  );
}

/** Runs the job again for the chosen past dates, after a second click that repeats them. */
function Rerun({
  job,
  from,
  to,
  option,
}: {
  job: string;
  from: string;
  to: string;
  option: JobHistory["rerun"];
}) {
  const run = useRerunJob();
  const [asking, setAsking] = useState(false);
  const yesterday = addDays(istDate(new Date()), -1);
  const last = to > yesterday ? yesterday : to;
  const dates = from === last ? longDay(from) : `${longDay(from)} to ${longDay(last)}`;
  if (!option.possible) return <p className="jd-muted">Run again: {option.note}</p>;
  if (from > yesterday)
    return <p className="jd-muted">To run it again, choose a period that starts before today.</p>;
  if (daysBetween(from, last) >= option.maxDays)
    return (
      <p className="jd-muted">To run it again, choose at most {fmt(option.maxDays)} days before today.</p>
    );
  return (
    <div className="jd-rerun">
      {asking ? (
        <>
          <p className="jd-text">
            Run {job} again for {dates}? {option.note}
          </p>
          <button
            type="button"
            className="ops-btn ops-btn-main"
            disabled={run.isPending}
            onClick={() => {
              run.mutate(
                { job, from, to: last },
                {
                  onSettled: () => {
                    setAsking(false);
                  },
                },
              );
            }}
          >
            {run.isPending ? "Starting…" : "Yes, run it again"}
          </button>
          <button
            type="button"
            className="ops-btn"
            disabled={run.isPending}
            onClick={() => {
              setAsking(false);
            }}
          >
            Cancel
          </button>
        </>
      ) : (
        <button
          type="button"
          className="ops-btn"
          onClick={() => {
            run.reset();
            setAsking(true);
          }}
        >
          Run again for {dates}
        </button>
      )}
      {run.isSuccess && (
        <p className="jd-ok" role="status">
          {run.data.message}
        </p>
      )}
      {run.isError && (
        <p className="jd-error" role="alert">
          Not started: {run.error.message}
        </p>
      )}
    </div>
  );
}

function Result({ data, more, full }: { data: JobHistory; more: () => void; full: boolean }) {
  const h = data.history;
  const s = h.summary;
  return (
    <>
      <dl className="jd-totals">
        <Total label="Runs" value={fmt(s.runs)} />
        <Total label="Succeeded" value={fmt(s.succeeded)} className="jd-ok" />
        <Total label="Partial" value={fmt(s.partial)} className={s.partial ? "jd-warn" : undefined} />
        <Total label="Failed" value={fmt(s.failed)} className={s.failed ? "jd-bad" : undefined} />
        <Total label="Usually takes" value={duration(s.typicalSeconds)} />
        <Total label="Longest" value={duration(s.longestSeconds)} />
      </dl>
      {s.runs === 0 && (
        <p className="jd-text">
          This job recorded no run in this period. A check that finds nothing to do is not recorded as a run.
        </p>
      )}
      {h.days.length > 1 && (
        <div className="jd-scroll">
          <table className="jd-table jd-days" aria-label="Each day">
            <thead>
              <tr>
                <th>Day</th>
                <th>Succeeded</th>
                <th>Partial</th>
                <th>Failed</th>
              </tr>
            </thead>
            <tbody>
              {h.days.toReversed().map((d) => (
                <tr key={d.day}>
                  <td>{dayName(d.day)}</td>
                  <td>{fmt(d.succeeded)}</td>
                  <td className={d.partial ? "jd-warn" : undefined}>{fmt(d.partial)}</td>
                  <td className={d.failed ? "jd-bad" : undefined}>{fmt(d.failed)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {s.runs > 0 && (
        <>
          <h3 className="jd-sub">Runs, newest first</h3>
          {h.runs.length > 0 ? (
            <RunTable runs={h.runs} label={`Runs of ${h.job}`} />
          ) : (
            <p className="jd-text">No run had this outcome.</p>
          )}
          {h.matching > h.runs.length && (
            <p className="jd-muted">
              Showing {fmt(h.runs.length)} of {fmt(h.matching)}.{" "}
              {full ? (
                "Choose a shorter period to see the rest."
              ) : (
                <button type="button" className="ops-btn" onClick={more}>
                  Show more
                </button>
              )}
            </p>
          )}
        </>
      )}
      <h3 className="jd-sub">Who ran, paused or resumed it</h3>
      {data.actions.length > 0 ? (
        <AuditTable entries={data.actions} label={`Actions on ${h.job}`} />
      ) : (
        <p className="jd-text">Nobody ran, paused or resumed this job by hand in this period.</p>
      )}
    </>
  );
}

function Total({ label, value, className }: { label: string; value: string; className?: string }) {
  return (
    <div>
      <dt>{label}</dt>
      <dd className={className}>{value}</dd>
    </div>
  );
}
