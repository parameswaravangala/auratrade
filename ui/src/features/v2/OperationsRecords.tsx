import { z } from "zod";
import { useQuery } from "@tanstack/react-query";
import { ApiError, getJson } from "@/api/client";
import { useState } from "react";
import { Link } from "@tanstack/react-router";
import { useJobsDashboard, useStrategyHealth } from "@/api/queries";
import { istWhen } from "./jobs-format";
import "./job-controls.css";

const limits = z.object({
  feedHours: z.number().int().min(1).max(8760),
  quarantine: z.number().int().min(1).max(1000000),
  pipelineMinutes: z.number().int().min(1).max(1440),
  minimumTrades: z.number().int().min(0).max(1000000),
  longRunMinutes: z.number().int().min(1).max(10080),
  attentionFirst: z.boolean(),
});
const defaults = {
  feedHours: 24,
  quarantine: 1,
  pipelineMinutes: 60,
  minimumTrades: 0,
  longRunMinutes: 120,
  attentionFirst: true,
};
// eslint-disable-next-line react-refresh/only-export-components -- shared by the panels that flag records
export function useLimits() {
  const q = useQuery({
    queryKey: ["thresholds"],
    queryFn: ({ signal }) =>
      getJson("/api/v1/operations/configuration", z.array(z.object({ settings: limits })).min(1), { signal }),
    refetchInterval: 30000,
  });
  return { settings: q.data?.[0]?.settings ?? defaults, error: q.isError };
}
// eslint-disable-next-line react-refresh/only-export-components -- as above
export function minutesSince(value: string | null) {
  return value ? (Date.now() - Date.parse(value)) / 60000 : 0;
}
type Row = {
  name: string;
  state: string;
  note: string;
  facts: Record<string, string | number | null | undefined>;
  attention: boolean;
  url?: string;
};
const when = (value?: string | null) => (value ? istWhen(value) : "Unknown");
function Listing({
  rows,
  refresh,
  pending,
  error,
  description,
}: {
  rows: Row[];
  refresh: () => void;
  pending: boolean;
  error: boolean;
  description: string;
}) {
  const [term, setTerm] = useState("");
  const [alertOnly, setAlertOnly] = useState(false);
  const { settings, error: configError } = useLimits();
  const [selected, setOrder] = useState<string>();
  const order = selected ?? (settings.attentionFirst ? "Attention first" : "Reported order");
  const visible = rows.filter(
    (r) => (!alertOnly || r.attention) && JSON.stringify(r).toLowerCase().includes(term.toLowerCase().trim()),
  );
  if (order === "Name") visible.sort((a, b) => a.name.localeCompare(b.name));
  if (order === "Attention first") visible.sort((a, b) => Number(b.attention) - Number(a.attention));
  return (
    <section className="jobTools">
      {configError && <p role="alert">Shared thresholds unavailable. Showing cached settings or defaults.</p>}
      <p>{description} · Times in IST</p>
      <div className="jobLine">
        <input
          placeholder="Search names, status or ID"
          aria-label="Filter visible records"
          value={term}
          onChange={(e) => {
            setTerm(e.target.value);
          }}
        />
        <select
          aria-label="Record order"
          value={order}
          onChange={(e) => {
            setOrder(e.target.value);
          }}
        >
          <option>Reported order</option>
          <option>Attention first</option>
          <option>Name</option>
        </select>
        <label>
          <input
            type="checkbox"
            checked={alertOnly}
            onChange={(e) => {
              setAlertOnly(e.target.checked);
            }}
          />{" "}
          Needs review
        </label>
        <button onClick={refresh} disabled={pending}>
          {pending ? "Refreshing…" : "Refresh"}
        </button>
        {visible.length > 0 && (
          <a
            download="operations-view.json"
            href={
              "data:application/json;charset=utf-8," +
              encodeURIComponent(
                JSON.stringify(
                  { description, exportedAt: new Date().toISOString(), records: visible },
                  null,
                  2,
                ),
              )
            }
          >
            Export view
          </a>
        )}
      </div>
      {error && (
        <p role="alert">
          Some information could not be refreshed. Displayed results may be incomplete or stale.
        </p>
      )}
      {!pending && !error && (
        <p>
          {visible.length} of {rows.length} shown · {rows.filter((r) => r.attention).length} flagged for
          review
        </p>
      )}
      {visible.map((r, i) => (
        <article key={r.name + String(i)} className="opsRecord">
          <div className="jobLine">
            <strong>
              {r.url ? (
                <a href={r.url} rel="noreferrer" target="_blank">
                  {r.name} ↗
                </a>
              ) : (
                r.name
              )}
            </strong>
            <span className={r.attention ? "reviewFlag" : ""}>
              {r.attention ? "Review · " : ""}
              {r.state}
            </span>
          </div>
          <p>{r.note}</p>
          <dl>
            {Object.entries(r.facts).map(([label, value]) => (
              <div key={label}>
                <dt>{label}</dt>
                <dd>{value ?? "Unknown"}</dd>
              </div>
            ))}
          </dl>
        </article>
      ))}
      {!pending && !visible.length && (
        <p>{rows.length ? "No records match these filters." : "No records reported."}</p>
      )}
    </section>
  );
}
export function StartupFlow() {
  const q = useJobsDashboard();
  const groups = [
    {
      title: "Startup catch-up sequence",
      jobs: [
        ["instrument-master", "Instrument master"],
        ["", "Nifty 500 refresh"],
        ["eod-candles", "Daily candles"],
        ["price-adjustments", "Price adjustments"],
        ["regime-snapshot", "Regime request"],
      ],
    },
    {
      title: "Completion listeners",
      jobs: [
        ["watchlist-auto", "Watchlist"],
        ["eod-strategy-runs", "Strategy evaluation"],
        ["paper-trading", "Paper trading"],
      ],
    },
    { title: "After completion notification", jobs: [["backfill", "Historical backfill"]] },
  ] as const;
  return (
    <section className="jobTools workspace">
      <p>
        The sequence shows how startup checks are triggered. Each card uses the latest startup record in
        recent job history. Records can come from different restarts.
      </p>
      {q.isError && <p role="alert">Job history unavailable. The configured sequence is still shown.</p>}
      {groups.map(({ title, jobs }) => (
        <div key={title}>
          <h3>{title}</h3>
          {title === "Completion listeners" && (
            <p>
              These checks can start even if an earlier step failed. The notification does not guarantee fresh
              data.
            </p>
          )}
          <ol className="evidencePath">
            {jobs.map(([id, name], i) => {
              const job = q.data?.jobs.find((j) => j.name === id);
              const run = job?.history.find((h) => h.trigger === "STARTUP");
              const status = !id
                ? "Inline step"
                : q.isPending
                  ? "Checking…"
                  : (run?.status ?? (job ? "No recent startup run" : "Not reported"));
              return (
                <li key={name} data-state={run?.status ?? "NOT_RECORDED"}>
                  <strong>
                    {title === "Startup catch-up sequence" && String(i + 1) + " · "}
                    {name}
                  </strong>
                  <p>{status}</p>
                  {run && (
                    <>
                      <p>
                        Run #{run.id} · {istWhen(run.startedAt)}
                      </p>
                      <p>
                        {run.windowFrom} → {run.windowTo}
                      </p>
                    </>
                  )}
                </li>
              );
            })}
          </ol>
        </div>
      ))}
    </section>
  );
}
export function Strategies() {
  const { settings } = useLimits();
  const q = useStrategyHealth();
  if (q.error instanceof ApiError && q.error.code === "FEATURE_DISABLED" && !q.data)
    return (
      <section>
        <p role="status">
          Strategy health checks are disabled in this deployment. Validation status cannot be confirmed here.
        </p>
        <Link className="workspaceLink" to="/v2/strategy-studio">
          Open Strategy Studio
        </Link>
      </section>
    );
  return (
    <>
      <Link className="workspaceLink" to="/v2/strategy-studio">
        Open Strategy Studio
      </Link>
      <Listing
        description="Strategy lifecycle and latest validation. Missing validation is flagged for review."
        pending={q.isFetching}
        error={q.isError}
        refresh={() => void q.refetch()}
        rows={(q.data?.strategies ?? []).map((s) => ({
          name: s.name,
          state: s.lifecycle ?? "Unknown",
          attention:
            !s.validation?.passed ||
            (s.validation.oosTrades ?? 0) < settings.minimumTrades ||
            s.lastAttempt?.status === "FAILED",
          note: s.lastAttempt?.error ?? s.id,
          facts: {
            Validation: s.validation ? (s.validation.passed ? "Passed" : "Failed") : "No report",
            "Run ID": s.validation?.jobId,
            Start: s.validation?.from,
            "Out-of-sample start": s.validation?.oosStart,
            End: s.validation?.to,
            "Out-of-sample trades": s.validation?.oosTrades,
            "Max drawdown (%)": s.validation?.maxDrawdownPct,
            "Latest attempt": s.lastAttempt?.status,
          },
        }))}
      />
    </>
  );
}
export function Backtests() {
  const { settings } = useLimits();
  const q = useJobsDashboard();
  return (
    <>
      <Link className="workspaceLink" to="/v2/backtests">
        Open Backtest Studio
      </Link>
      <Listing
        description="Recent long-running jobs reported by the service, including validation and portfolio runs. Filter by type or ID."
        pending={q.isFetching}
        error={q.isError}
        refresh={() => void q.refetch()}
        rows={(q.data?.executions ?? []).map((e) => ({
          name: e.displayName,
          state: e.status,
          attention:
            /fail|cancel|partial/i.test(e.status) ||
            (["QUEUED", "RUNNING"].includes(e.status) &&
              minutesSince(e.createdAt) >= settings.longRunMinutes),
          note: e.error || e.message || e.type,
          facts: {
            "Run ID": e.id,
            Type: e.type,
            Stage: e.stageName,
            Created: when(e.createdAt),
            Started: when(e.startedAt),
            Finished: e.finishedAt
              ? when(e.finishedAt)
              : ["RUNNING", "QUEUED"].includes(e.status)
                ? "In progress"
                : "Unknown",
          },
        }))}
      />
    </>
  );
}
const review = z.array(
  z.object({
    job: z.string(),
    revision: z.number(),
    samples: z.number(),
    failed: z.number(),
    heldOut: z.number(),
    latest: z.string(),
    thresholdSeconds: z.number().nullable(),
    outliers: z.number(),
    baselineError: z.number().nullable(),
    candidateError: z.number().nullable(),
  }),
);
export function Reliability() {
  const result = useQuery({
    queryKey: ["reliability"],
    queryFn: ({ signal }) => getJson("/api/v1/operations/reliability", review, { signal }),
    refetchInterval: 60000,
  });
  const seconds = (n: number | null) => (n === null ? "Insufficient history" : n.toFixed(2) + " s");
  return (
    <>
      <section className="jobTools">
        <p>
          Every minute while open, the platform fits a log-normal runtime model per job from up to 10,000
          recent completed runs across all jobs. It reserves the newest fifth for comparison with the training
          median. Ties at the cutoff are excluded from scoring.
        </p>
        <p>
          Lower mean absolute error is better. Slow runs exceed the configured log-runtime threshold. No model
          is deployed. Change the sample and sensitivity under Settings.
        </p>
      </section>
      <Listing
        description="Review failures, partial runs and unusually long durations"
        pending={result.isFetching}
        error={result.isError}
        refresh={() => void result.refetch()}
        rows={(result.data ?? []).map((r) => ({
          name: r.job,
          state: !r.heldOut ? "Awaiting evidence" : r.outliers ? "Slow runs" : "Evaluated",
          attention: !!(r.failed || r.outliers),
          note: "Monitoring v" + String(r.revision) + " · Last completion " + when(r.latest),
          facts: {
            "Recent runs": r.samples,
            "Failed or partial": r.failed,
            "Held out": r.heldOut,
            "Slow runs": r.outliers,
            "Slow above": seconds(r.thresholdSeconds),
            "Median error (MAE)": seconds(r.baselineError),
            "Model error (MAE)": seconds(r.candidateError),
          },
        }))}
      />
    </>
  );
}
