import { JobsDashboardPanel } from "./JobsDashboardPanel";

import { AdministrationPanel } from "./AdministrationPanel";
import { OverviewExplorer } from "./OverviewExplorer";
import { sections, type Section } from "./operations-sections";
import { Link } from "@tanstack/react-router";
import { useRef, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { z } from "zod";
import { ApiError, getJson } from "@/api/client";
import {
  useCalendarCoverage,
  useIntelligenceLatency,
  useMe,
  useIntelligenceFeeds,
  useInstrumentNews,
  useSourceAvailability,
  useIndiaCpi,
  useIntelligencePublication,
  useSpecialistValidation,
  useValidatedIntelligenceReleases,
  useOperatorReviewQueue,
  useOperationsOverview,
  useOpsExplain,
  useRunJobNow,
  type OperatorReviewDecision,
  type OperatorReviewDraft,
} from "@/api/queries";
import type { OperationsOverview, OpsLevel } from "@/api/schemas";
import { duration, fmt, istWhen, relative } from "./jobs-format";
import { AnswerView, OpsCopilotPanel } from "./OpsCopilotPanel";
import { EodIntelligenceReport } from "./EodIntelligenceReport";
import "./operations-center-v2.css";

type Overview = OperationsOverview;
type Step = Overview["pipeline"][number];
type Resource = Overview["resources"][number];

const LEVEL_WORD: Record<OpsLevel, string> = {
  OK: "OK",
  INFO: "INFO",
  WARN: "WARN",
  FAIL: "FAIL",
  OFF: "OFF",
};

function Dot({ level }: { level: OpsLevel }) {
  return <span className={`oc-dot oc-${level.toLowerCase()}`} aria-hidden="true" />;
}

function Panel(props: { title: string; meta?: string; className?: string; children: React.ReactNode }) {
  return (
    <section className={`oc-panel ${props.className ?? ""}`} aria-label={props.title}>
      <header className="oc-panel-head">
        <h2>{props.title}</h2>
        {props.meta && <span className="oc-meta">{props.meta}</span>}
      </header>
      <div className="oc-panel-body">{props.children}</div>
    </section>
  );
}

/** Checks fine out of checks counted: a count, never a score. */
function StatusBlock({ o }: { o: Overview }) {
  const r = 46;
  const c = 2 * Math.PI * r;
  const share = o.checksTotal === 0 ? 0 : o.checksOk / o.checksTotal;
  const tone = o.status === "HEALTHY" ? "ok" : o.status === "ATTENTION" ? "warn" : "fail";
  return (
    <section className="oc-panel oc-status" aria-label="Platform status">
      <svg
        width="112"
        height="112"
        viewBox="0 0 112 112"
        role="img"
        aria-label={`${o.checksOk} of ${o.checksTotal} checks fine`}
      >
        <circle cx="56" cy="56" r={r} className="oc-ring-track" />
        <circle
          cx="56"
          cy="56"
          r={r}
          className={`oc-ring oc-stroke-${tone}`}
          strokeDasharray={`${share * c} ${c}`}
          transform="rotate(-90 56 56)"
        />
        <text x="56" y="56" textAnchor="middle" className="oc-ring-value">
          {o.checksOk}/{o.checksTotal}
        </text>
        <text x="56" y="73" textAnchor="middle" className="oc-ring-label">
          CHECKS FINE
        </text>
      </svg>
      <div className="oc-status-text">
        <span className="oc-label">Platform status</span>
        <strong className={`oc-headline oc-text-${tone}`}>{o.headline}</strong>
        <span className="oc-muted">
          Session {o.day} · updated {istWhen(o.generatedAt)}
        </span>
      </div>
    </section>
  );
}

function Kpis({ o }: { o: Overview }) {
  const items = [
    { label: "Running now", value: o.counts.runningNow, tone: o.counts.runningNow > 0 ? "run" : "" },
    { label: "Runs today", value: o.counts.runsToday, tone: "" },
    { label: "Completed", value: o.counts.completedToday, tone: "ok" },
    { label: "Failed", value: o.counts.failedToday, tone: o.counts.failedToday > 0 ? "fail" : "" },
    { label: "Long runs today", value: o.counts.executionsToday, tone: "" },
  ];
  return (
    <section className="oc-panel oc-kpis" aria-label="Today's counts">
      {items.map((k) => (
        <div key={k.label} className="oc-kpi">
          <span className="oc-label">{k.label}</span>
          <span className={`oc-kpi-value ${k.tone ? `oc-text-${k.tone}` : ""}`}>{fmt(k.value)}</span>
        </div>
      ))}
    </section>
  );
}

function Pipeline({
  steps,
  selected,
  onSelect,
}: {
  steps: Step[];
  selected: string | null;
  onSelect: (job: string) => void;
}) {
  return (
    <ol className="oc-pipeline">
      {steps.map((s, i) => (
        <li key={s.job} className="oc-step-wrap">
          <button
            type="button"
            className={`oc-step oc-border-${s.level.toLowerCase()} ${selected === s.job ? "oc-step-on" : ""}`}
            aria-pressed={selected === s.job}
            aria-label={`${s.job}: ${s.status.toLowerCase()}`}
            onClick={() => {
              onSelect(s.job);
            }}
          >
            <span className="oc-step-head">
              <Dot level={s.level} />
              <span className="oc-mono">{s.job}</span>
            </span>
            <span className="oc-muted">{s.schedule ?? "no schedule"}</span>
            <span className="oc-step-last">
              {s.lastStartedAt ? (
                <>
                  {istWhen(s.lastStartedAt)} · {duration(s.lastSeconds)}
                  {s.lastItemsOk !== null && <> · {fmt(s.lastItemsOk)} ok</>}
                </>
              ) : (
                "never ran"
              )}
            </span>
            <span className={s.ranToday ? "oc-tag oc-tag-on" : "oc-tag"}>
              {s.ranToday ? "RAN TODAY" : "NOT TODAY"}
            </span>
          </button>
          {i < steps.length - 1 && <span className="oc-connector" aria-hidden="true" />}
        </li>
      ))}
    </ol>
  );
}

/** Facts about one pipeline step, from the backend, with its Run now control. */
function Inspector({
  step,
  explain,
  executionOn,
}: {
  step: Step;
  explain: ReturnType<typeof useOpsExplain>;
  executionOn: boolean;
}) {
  const run = useRunJobNow();
  const mine = explain.variables === step.job;
  return (
    <div className="oc-inspector" role="region" aria-label={`Inspector ${step.job}`}>
      <dl className="oc-facts">
        <dt>Job</dt>
        <dd className="oc-mono">{step.job}</dd>
        <dt>What it does</dt>
        <dd>{step.purpose ?? "—"}</dd>
        <dt>Status</dt>
        <dd>
          <Dot level={step.level} /> {step.status}
        </dd>
        <dt>Next run</dt>
        <dd>
          {step.nextRun
            ? `${istWhen(step.nextRun)} (${relative(step.nextRun)})`
            : "not scheduled in this process"}
        </dd>
        <dt>Covered through</dt>
        <dd>{step.coveredThrough ?? "—"}</dd>
        <dt>Last run</dt>
        <dd>
          {step.lastStartedAt
            ? `${istWhen(step.lastStartedAt)} · ${duration(step.lastSeconds)} · ${fmt(step.lastItemsOk ?? 0)} ok, ${fmt(step.lastItemsFailed ?? 0)} failed`
            : "never"}
        </dd>
        <dt>Recorded detail</dt>
        <dd className={step.level === "FAIL" ? "oc-text-fail oc-mono" : "oc-mono"}>
          {step.lastDetail ?? "—"}
        </dd>
      </dl>
      <div className="oc-inspector-actions">
        <button
          type="button"
          className="oc-btn"
          disabled={run.isPending || step.status === "RUNNING" || !executionOn}
          title={
            executionOn
              ? undefined
              : "Job execution is disabled in this process (auratrade.jobs.enabled is false)"
          }
          onClick={() => {
            run.mutate(step.job);
          }}
        >
          {run.isPending ? "Starting…" : `Run ${step.job} now`}
        </button>
        <button
          type="button"
          className="oc-btn oc-btn-quiet"
          disabled={explain.isPending}
          onClick={() => {
            explain.mutate(step.job);
          }}
        >
          {explain.isPending && mine ? "Explaining…" : `Explain ${step.job}`}
        </button>
        {run.isSuccess && <span className="oc-muted">Started; refreshing.</span>}
        {run.isError && <span className="oc-text-fail">{run.error.message}</span>}
      </div>
      {mine && explain.isError && (
        <p className="oc-text-fail oc-span-all">Explain failed: {explain.error.message}</p>
      )}
      {mine && explain.data && (
        <div className="oc-span-all">
          <AnswerView a={explain.data} label={`Explanation of ${step.job}`} />
        </div>
      )}
    </div>
  );
}

function Sparkline({ r }: { r: Resource }) {
  if (r.series.length < 2) return <span className="oc-muted">sampling…</span>;
  const hi = Math.max(...r.series, r.max ?? 0, 1);
  const pts = r.series
    .map((v, i) => `${((i / (r.series.length - 1)) * 160).toFixed(1)},${(30 - (v / hi) * 28).toFixed(1)}`)
    .join(" ");
  return (
    <svg
      className="oc-spark"
      viewBox="0 0 160 32"
      preserveAspectRatio="none"
      role="img"
      aria-label={`${r.name}, last ${r.series.length} samples`}
    >
      <polyline points={pts} />
    </svg>
  );
}

function resourceValue(r: Resource): string {
  if (r.value === null) return "—";
  const v = `${fmt(r.value)}${r.unit === "%" ? "%" : r.unit ? ` ${r.unit}` : ""}`;
  return r.max !== null && r.unit !== "%" ? `${v} of ${fmt(r.max)}${r.unit ? ` ${r.unit}` : ""}` : v;
}

const ALERT_FILTERS = ["ALL", "FAIL", "WARN", "INFO"] as const;

const LATENCY_STAGE: Record<string, string> = {
  PUBLICATION_TO_DETECTION: "Publication to detection",
  AVAILABILITY_TO_DETECTION: "Availability to detection",
  DETECTION_TO_RECORDED: "Detection to evidence recorded",
  INGESTION_TO_RECORDED: "Ingestion to evidence recorded",
};

const realtimeCount = z.number().int().nonnegative();
const realtimeDiagnostics = z.object({
  connections: realtimeCount,
  delivery: z.object({
    accepted: realtimeCount,
    skipped: realtimeCount,
    rejected: realtimeCount,
    completed: realtimeCount,
    failed: realtimeCount,
    busy: realtimeCount,
  }),
  pendingRecommendationEvents: realtimeCount,
});

function RealtimeDiagnosticsPanel() {
  const me = useMe();
  const owner = me.data?.role === "OWNER";
  const query = useQuery({
    queryKey: ["operations", "realtime-diagnostics", me.data?.id],
    queryFn: ({ signal }) => getJson("/api/v1/events/diagnostics", realtimeDiagnostics, { signal }),
    enabled: owner,
    refetchInterval: 5_000,
    retry: false,
  });
  if (!owner) return null;
  const data = query.data;
  return (
    <Panel title="Real-time delivery" meta="This process · refreshes every 5 s" className="oc-span-12">
      {query.isPending && <p className="oc-muted">Loading stream diagnostics…</p>}
      {query.isError && (
        <p role="alert" className="oc-text-warn">
          {query.error instanceof ApiError && query.error.status === 404
            ? "Real-time diagnostics are not available; verify the backend feature flags."
            : "Real-time diagnostics unavailable."}
        </p>
      )}
      {data && !query.isError && (
        <>
          <dl className="oc-facts">
            <dt>Active streams</dt>
            <dd>{fmt(data.connections)}</dd>
            <dt>Busy streams</dt>
            <dd>{fmt(data.delivery.busy)}</dd>
            <dt>Accepted tasks</dt>
            <dd>{fmt(data.delivery.accepted)}</dd>
            <dt>Completed tasks</dt>
            <dd>{fmt(data.delivery.completed)}</dd>
            <dt>Skipped busy cycles</dt>
            <dd>{fmt(data.delivery.skipped)}</dd>
            <dt>Rejected tasks</dt>
            <dd>{fmt(data.delivery.rejected)}</dd>
            <dt>Failed tasks</dt>
            <dd>{fmt(data.delivery.failed)}</dd>
            <dt>Unacknowledged recommendation events</dt>
            <dd>{fmt(data.pendingRecommendationEvents)}</dd>
          </dl>
          <p className="oc-muted">
            Counters reset on process restart. Completed tasks do not prove browser receipt. Recommendation
            refresh hints do not acknowledge the durable outbox.
          </p>
        </>
      )}
    </Panel>
  );
}

function IntelligenceLatencyPanel() {
  const latency = useIntelligenceLatency();
  const rows = latency.data ?? [];
  const lag = (value: number | null) => (value === null ? "—" : `${value.toFixed(1)} ms`);

  return (
    <Panel title="Market intelligence latency" meta="Past 24 hours" className="oc-span-12">
      {latency.isPending && <p className="oc-muted">Loading latency observations…</p>}
      {latency.isError && <p className="oc-text-fail">Latency observations unavailable.</p>}
      {latency.isSuccess && rows.length === 0 && (
        <p className="oc-muted">No market intelligence events were recorded in this window.</p>
      )}
      {rows.length > 0 && (
        <table className="oc-table" aria-label="Market intelligence latency">
          <thead>
            <tr>
              <th>Source</th>
              <th>Event type</th>
              <th>Stage</th>
              <th>Samples</th>
              <th>Missing</th>
              <th>Invalid</th>
              <th>P50</th>
              <th>P95</th>
              <th>P99</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((row) => (
              <tr key={JSON.stringify([row.source, row.eventType, row.stage])}>
                <td>{row.source}</td>
                <td>{row.eventType.replaceAll("_", " ")}</td>
                <td>{LATENCY_STAGE[row.stage] ?? row.stage}</td>
                <td>{row.samples}</td>
                <td>{row.missing}</td>
                <td>{row.invalid}</td>
                <td>{lag(row.p50Ms)}</td>
                <td>{lag(row.p95Ms)}</td>
                <td>{lag(row.p99Ms)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </Panel>
  );
}

function IntelligenceFeedsPanel({ configure }: { configure: (id: string) => void }) {
  const { inventory: feeds, action } = useIntelligenceFeeds();
  const label = (value: string) =>
    value === "NOT_ALLOWLISTED"
      ? "Source not approved"
      : value === "NETWORK_DISABLED"
        ? "External access off"
        : value.toLowerCase().replaceAll("_", " ");
  return (
    <Panel title="Intelligence feeds" className="oc-span-12">
      {feeds.isPending && <p>Loading feeds…</p>}
      {feeds.isError && <p role="alert">The feed inventory is unavailable.</p>}
      {action.isError && <p role="alert">{action.error.message}</p>}
      {feeds.data && (
        <table className="oc-table" aria-label="Intelligence feeds">
          <thead>
            <tr>
              <th>Source</th>
              <th>Readiness</th>
              <th>Health</th>
              <th>Last attempt</th>
              <th>Last success</th>
              <th>Last event seen</th>
              <th>Stored</th>
              <th>Quarantined</th>
              <th>Collection</th>
            </tr>
          </thead>
          <tbody>
            {feeds.data.map((feed) => (
              <tr key={feed.id}>
                <td>
                  <a href={feed.sourceReference} target="_blank" rel="noreferrer">
                    {feed.name}
                  </a>
                  <span className="oc-muted">
                    {" "}
                    · {feed.type} · {feed.region}
                  </span>
                </td>
                <td>{label(feed.readiness)}</td>
                <td>
                  {label(feed.health)}
                  {feed.retryAt && <small> · Retry after {istWhen(feed.retryAt)}</small>}
                </td>
                <td>{feed.lastAttempt ? istWhen(feed.lastAttempt) : "—"}</td>
                <td>{feed.lastSuccess ? istWhen(feed.lastSuccess) : "—"}</td>
                <td>{feed.lastEventSeen ? istWhen(feed.lastEventSeen) : "—"}</td>
                <td>{feed.enabled === null ? "—" : feed.storedCount}</td>
                <td>{feed.enabled === null ? "—" : feed.quarantinedCount}</td>
                <td>
                  {feed.controllable && feed.enabled !== null && feed.intervalMinutes !== null ? (
                    <details>
                      <summary>{feed.enabled ? "Scheduled" : "Paused"}</summary>
                      <button
                        onClick={() => {
                          configure(feed.id);
                        }}
                      >
                        Configure schedule
                      </button>
                      <button
                        type="button"
                        disabled={
                          action.isPending || feed.health === "RUNNING" || feed.health === "RATE_LIMITED"
                        }
                        onClick={() => {
                          action.mutate({ id: feed.id });
                        }}
                      >
                        Run check now
                      </button>
                    </details>
                  ) : feed.intervalMinutes !== null ? (
                    <button
                      type="button"
                      onClick={() => {
                        configure(feed.id);
                      }}
                    >
                      Review schedule
                    </button>
                  ) : (
                    <span className="oc-muted">On demand</span>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </Panel>
  );
}

function InstrumentNewsPanel() {
  const news = useInstrumentNews();
  return (
    <Panel title="Upstox instrument news" className="oc-span-12">
      {news.isPending && <p>Loading instrument news…</p>}
      {news.isError && <p role="alert">The Upstox news source is unavailable.</p>}
      {news.data?.configured === false && <p>No Upstox news watchlist is configured.</p>}
      {news.data?.configured && (
        <>
          <p>
            Specialist validation pending
            {news.data.observedAt && ` · Observed ${istWhen(news.data.observedAt)}`}
          </p>
          {news.data.stories.length === 0 && <p>No articles returned for the configured watchlist.</p>}
          <ul>
            {news.data.stories.map((story) => (
              <li key={story.sourceUrl}>
                <a href={story.sourceUrl} target="_blank" rel="noreferrer">
                  {story.headline}
                </a>
                <span className="oc-muted">
                  {" "}
                  · Upstox{story.publisherTime && ` · Published ${istWhen(story.publisherTime)}`}
                </span>
              </li>
            ))}
          </ul>
        </>
      )}
    </Panel>
  );
}

function IndiaCpiPanel() {
  const [period, setPeriod] = useState("");
  const cpi = useIndiaCpi();
  return (
    <Panel title="India headline CPI" className="oc-span-12">
      <form
        onSubmit={(event) => {
          event.preventDefault();
          cpi.mutate(period);
        }}
      >
        <label>
          Reference month{" "}
          <input
            type="month"
            required
            min="2024-01"
            value={period}
            onChange={(event) => {
              setPeriod(event.target.value);
            }}
          />
        </label>
        <button type="submit" disabled={cpi.isPending || !period}>
          {cpi.isPending ? "Loading…" : "Fetch CPI"}
        </button>
      </form>
      {cpi.isError && <p role="alert">{cpi.error.message}</p>}
      {cpi.data && (
        <dl>
          <dt>Period</dt>
          <dd>{cpi.data.period}</dd>
          <dt>CPI index (2024 = 100)</dt>
          <dd>{cpi.data.index.toFixed(2)}</dd>
          <dt>Annual inflation</dt>
          <dd>
            {cpi.data.inflationPercent === null ? "Unavailable" : `${cpi.data.inflationPercent.toFixed(2)}%`}
          </dd>
          <dt>Observed by AuraTrade</dt>
          <dd>{istWhen(cpi.data.observedAt)}</dd>
          <dt>Source</dt>
          <dd>
            <a href={cpi.data.sourceUrl} target="_blank" rel="noreferrer">
              {cpi.data.attribution}
            </a>
          </dd>
        </dl>
      )}
    </Panel>
  );
}

function SpecialistValidationPanel() {
  const { status, update } = useSpecialistValidation();
  const data = status.data;

  return (
    <Panel title="Specialist validation" className="oc-span-12">
      {status.isPending && <p>Loading specialist validation…</p>}
      {status.isError && <p role="alert">Specialist validation status is unavailable.</p>}
      {data && (
        <>
          <label>
            <input
              type="checkbox"
              role="switch"
              checked={data.setting.enabled}
              disabled={update.isPending || (!data.available && !data.setting.enabled)}
              onChange={(event) => {
                update.mutate(event.target.checked);
              }}
            />{" "}
            Automatic specialist validation
          </label>
          {!data.available && (
            <p>
              Automatic dispatch requires a qualified source, independent verification evidence and a
              configured specialist.
            </p>
          )}
          <p>
            {data.workload.queued} queued · {data.workload.inFlight} in flight
          </p>
          {data.setting.changedAt && (
            <p>
              Last changed {istWhen(data.setting.changedAt)} by {data.setting.changedBy}
            </p>
          )}
        </>
      )}
      {update.isError && <p role="alert">{update.error.message}</p>}
    </Panel>
  );
}

function IntelligencePublicationPanel() {
  const { mode, previews, update } = useIntelligencePublication();
  const { recent } = useValidatedIntelligenceReleases();
  const provisional = mode.data?.mode === "PROVISIONAL";
  return (
    <Panel title="Market intelligence publication" className="oc-span-12">
      {mode.isPending && <p>Loading publication mode…</p>}
      {mode.isError && <p role="alert">Publication mode is unavailable.</p>}
      {mode.data && (
        <>
          <label>
            <input
              type="checkbox"
              checked={provisional}
              disabled={update.isPending}
              onChange={(event) => {
                update.mutate(event.target.checked ? "PROVISIONAL" : "STRICT");
              }}
            />{" "}
            Allow provisional event previews
          </label>
          <p>Mode {provisional ? "Provisional" : "Strict"}</p>
        </>
      )}
      {update.isError && <p role="alert">Could not save the publication mode.</p>}
      <h3>Validated releases</h3>
      {recent.isError && <p role="alert">Validated releases are unavailable.</p>}
      {recent.data?.length === 0 && <p>No validated releases recorded.</p>}
      {!!recent.data?.length && (
        <ul>
          {recent.data.map((item) => (
            <li key={item.traceId}>
              <Link to="/v2/operations/intelligence-trace" search={{ trace: item.traceId }}>
                {item.summary}
              </Link>
              {" · "}
              {istWhen(item.releasedAt)}
            </li>
          ))}
        </ul>
      )}
      {provisional && (
        <>
          <p className="oc-text-warn">Provisional — specialist validation pending.</p>
          {previews.isError && <p role="alert">Provisional events are unavailable.</p>}
          {previews.data?.length === 0 && <p>No eligible events from approved sources.</p>}
          {!!previews.data?.length && (
            <ul>
              {previews.data.map((item) => (
                <li key={item.traceId}>
                  <strong>
                    <Link to="/v2/operations/intelligence-trace" search={{ trace: item.traceId }}>
                      {item.eventType}
                    </Link>
                  </strong>
                  {" · "}
                  <a href={item.sourceUrl} target="_blank" rel="noreferrer">
                    {item.source}
                  </a>
                  {" · "}
                  {istWhen(item.sourceAvailableAt)}
                  {" · "}
                  <span className="oc-text-warn">Specialist validation pending</span>
                  <details>
                    <summary>Event evidence</summary>
                    <p className="oc-text-warn">Provisional event. Specialist validation pending.</p>
                    <dl>
                      <dt>Source availability</dt>
                      <dd>{istWhen(item.sourceAvailableAt)}</dd>
                      <dt>Source publication</dt>
                      <dd>{item.publishedAt ? istWhen(item.publishedAt) : "Unknown"}</dd>
                    </dl>
                  </details>
                </li>
              ))}
            </ul>
          )}
        </>
      )}
    </Panel>
  );
}

function SourceAvailabilityPanel() {
  const { pending, verify } = useSourceAvailability();
  return (
    <Panel title="Source availability review" className="oc-span-12">
      {pending.isPending && <p>Loading source evidence…</p>}
      {pending.isError && <p role="alert">Source availability review is unavailable.</p>}
      {pending.data?.length === 0 && <p>No events awaiting release-time evidence.</p>}
      {verify.isError && <p role="alert">{verify.error.message}</p>}
      {verify.data && (
        <p role="status">
          Evidence recorded. Revised trace {verify.data.revisedTraceId} · {verify.data.assessment.stage}
        </p>
      )}
      {pending.data?.map((item) => (
        <details key={item.traceId}>
          <summary>
            {item.source} · {item.title}
          </summary>
          <p>
            <a href={item.sourceUrl} target="_blank" rel="noreferrer">
              Open publisher source
            </a>
          </p>
          <p>
            Source-reported publication{" "}
            {item.reportedPublication
              ? istWhen(item.reportedPublication)
              : (item.rawPublicationTime ?? "Unknown")}{" "}
            · First seen {istWhen(item.firstSeen)}
          </p>
          <Link to="/v2/operations/intelligence-trace" search={{ trace: item.traceId }}>
            Open event trace
          </Link>
          <form
            onSubmit={(event) => {
              event.preventDefault();
              const form = new FormData(event.currentTarget);
              const reported = form.get("released");
              const evidenceUrl = form.get("evidence");
              const reason = form.get("reason");
              if (
                typeof reported !== "string" ||
                typeof evidenceUrl !== "string" ||
                typeof reason !== "string"
              ) {
                return;
              }
              verify.mutate({
                traceId: item.traceId,
                availableAt: reported.length === 16 ? `${reported}:00+05:30` : `${reported}+05:30`,
                evidenceUrl,
                reason,
              });
            }}
          >
            <label>
              Documented public release (IST){" "}
              <input name="released" type="datetime-local" required step={1} />
            </label>
            <label>
              Publisher evidence URL{" "}
              <input name="evidence" type="url" required defaultValue={item.sourceUrl} />
            </label>
            <label>
              How the source confirms this release time <textarea name="reason" required maxLength={1000} />
            </label>
            <button type="submit" disabled={verify.isPending}>
              Record evidence and re-screen
            </button>
          </form>
        </details>
      ))}
    </Panel>
  );
}

function SpecialistReviewPanel() {
  const { queue, action, reprocess } = useOperatorReviewQueue();
  const decisionLabel = { APPROVED: "Approved", REJECTED: "Rejected", RETURNED: "Returned" };
  return (
    <Panel title="Specialist review queue" className="oc-span-12">
      {queue.isPending && <p>Loading specialist drafts…</p>}
      {queue.isError && <p role="alert">The specialist review queue is unavailable.</p>}
      {queue.data?.drafts.length === 0 && <p>No specialist drafts to review.</p>}
      {action.isError && <p role="alert">Could not save the review action. Refresh and retry.</p>}
      {reprocess.isError && (
        <p role="alert">Could not reprocess the draft. Check whether specialist shadow review is enabled.</p>
      )}
      {queue.data?.drafts.map((draft) => (
        <details key={draft.draftVersion}>
          <summary>
            {draft.source} · {draft.decision ? decisionLabel[draft.decision] : "Review required"}
            {" · "}
            {draft.reviewer ?? "Unassigned"}
            {draft.completedAt && ` · ${relative(draft.completedAt)}`}
          </summary>
          <p>{draft.summary}</p>
          <dl>
            <dt>Flag</dt>
            <dd>{draft.flag ?? "Specialist validation pending"}</dd>
            <dt>Source evidence</dt>
            <dd>
              <a href={draft.sourceUrl} target="_blank" rel="noreferrer">
                [E1] {draft.source}
              </a>
            </dd>
            <dt>Published by source</dt>
            <dd>{draft.publishedAt ? istWhen(draft.publishedAt) : "Unknown"}</dd>
            <dt>Source availability</dt>
            <dd>{draft.availableAt ? istWhen(draft.availableAt) : "Unknown"}</dd>
            <dt>Event trace</dt>
            <dd>
              <Link to="/v2/operations/intelligence-trace" search={{ trace: draft.traceId }}>
                {draft.traceId}
              </Link>
            </dd>
            {draft.decision && (
              <>
                <dt>Decision reason</dt>
                <dd>{draft.decisionReason}</dd>
                <dt>Decision time</dt>
                <dd>{draft.decidedAt ? istWhen(draft.decidedAt) : "Unknown"}</dd>
              </>
            )}
          </dl>
          {!draft.reviewer && (
            <button
              type="button"
              disabled={action.isPending}
              onClick={() => {
                action.mutate({ draft });
              }}
            >
              Claim draft
            </button>
          )}
          {draft.reviewer === queue.data.viewer && !draft.decision && (
            <ReviewDecisionForm draft={draft} pending={action.isPending} save={action.mutate} />
          )}
          {draft.decision === "RETURNED" && draft.canReturn && (
            <button
              type="button"
              disabled={reprocess.isPending}
              onClick={() => {
                reprocess.mutate(draft.traceId);
              }}
            >
              Reprocess draft
            </button>
          )}
        </details>
      ))}
    </Panel>
  );
}

function ReviewDecisionForm({
  draft,
  pending,
  save,
}: {
  draft: OperatorReviewDraft;
  pending: boolean;
  save: (review: { draft: OperatorReviewDraft; decision: OperatorReviewDecision; reason: string }) => void;
}) {
  const [decision, setDecision] = useState<OperatorReviewDecision>("APPROVED");
  const [reason, setReason] = useState("");
  return (
    <form
      onSubmit={(event) => {
        event.preventDefault();
        save({ draft, decision, reason });
      }}
    >
      <label>
        Decision{" "}
        <select
          value={decision}
          onChange={(event) => {
            setDecision(event.target.value as OperatorReviewDecision);
          }}
        >
          <option value="APPROVED">Approve for validation</option>
          <option value="REJECTED">Reject</option>
          {draft.canReturn && <option value="RETURNED">Return for reprocessing</option>}
        </select>
      </label>
      <label>
        Reason{" "}
        <textarea
          required
          maxLength={1000}
          value={reason}
          onChange={(event) => {
            setReason(event.target.value);
          }}
        />
      </label>
      <button type="submit" disabled={pending || !reason.trim()}>
        Record decision
      </button>
    </form>
  );
}

/** Historical target for regime warm-up; missing years are not necessarily current-session blockers. */
const CALENDAR_HISTORY_TARGET = 2014;

function TradingCalendarHealth({ overview }: { overview: Overview }) {
  const coverage = useCalendarCoverage();
  const c = coverage.data;
  const year = c ? Number(c.today.slice(0, 4)) : null;
  const missingHistory =
    c && year !== null
      ? Array.from(
          { length: Math.max(0, year - CALENDAR_HISTORY_TARGET) },
          (_, i) => CALENDAR_HISTORY_TARGET + i,
        ).filter((y) => !c.coveredYears.includes(y))
      : [];
  const affected = overview.alerts.filter((a) =>
    /calendar not covered|no trading calendar loaded|CalendarNotCoveredException/i.test(a.detail ?? ""),
  );

  return (
    <Panel title="Trading Calendar Health" meta="NSE equity sessions" className="oc-span-12">
      {coverage.isPending && <p className="oc-muted">Checking loaded calendar…</p>}
      {coverage.isError && (
        <p role="alert" className="oc-text-warn">
          Calendar coverage could not be refreshed.{" "}
          {c ? "Showing the last available result." : "Coverage unknown."}
        </p>
      )}
      {c && year !== null && (
        <>
          <div className="oc-cal-summary">
            <div>
              <span className="oc-label">Loaded years</span>
              <strong>{c.coveredYears.length ? c.coveredYears.join(", ") : "None"}</strong>
            </div>
            <div>
              <span className="oc-label">Current year · {year}</span>
              <strong className={c.todayCovered ? "oc-text-ok" : "oc-text-fail"}>
                {c.todayCovered ? "Covered" : "Not covered"}
              </strong>
            </div>
            <div>
              <span className="oc-label">Next year · {year + 1}</span>
              <strong className={c.nextYearCovered ? "oc-text-ok" : "oc-text-warn"}>
                {c.nextYearCovered ? "Covered" : "Not loaded"}
              </strong>
            </div>
            <div>
              <span className="oc-label">Next trading session</span>
              <strong>{c.nextSession ?? "Unknown"}</strong>
            </div>
          </div>
          {!c.todayCovered && (
            <p role="alert" className="oc-text-fail">
              Current-year calendar missing. Date-dependent jobs cannot safely determine trading sessions.
            </p>
          )}
          {!c.nextYearCovered && (
            <p className="oc-text-warn">
              Load the verified NSE {year + 1} calendar before 1 January {year + 1}. Publication status must
              be checked with NSE.
            </p>
          )}
          <p className="oc-muted">
            Historical target: {CALENDAR_HISTORY_TARGET}–{year}. Missing historical years:{" "}
            {missingHistory.length ? missingHistory.join(", ") : "None"}. Historical gaps may affect
            backtesting and regime warm-up; they do not automatically block current recommendations.
          </p>
          {c.coverageWarning && <p className="oc-muted">{c.coverageWarning}</p>}
          <details>
            <summary>Loaded holidays and special sessions</summary>
            <ul className="oc-list">
              {c.years.map((y) => (
                <li key={y.year}>
                  <details>
                    <summary>
                      {y.year} · {y.tradingDays} trading days · {y.holidays.length} holidays ·{" "}
                      {y.specialSessions.length} special sessions
                    </summary>
                    <ul>
                      {y.holidays.map((d) => (
                        <li key={d.date}>
                          Closed · {d.date} · {d.name}
                        </li>
                      ))}
                      {y.specialSessions.map((d) => (
                        <li key={d.date}>
                          Special session · {d.date} · {d.name}
                        </li>
                      ))}
                    </ul>
                  </details>
                </li>
              ))}
            </ul>
          </details>
        </>
      )}
      <div className="oc-cal-actions">
        <button
          type="button"
          className="oc-btn oc-btn-quiet"
          disabled={coverage.isFetching}
          onClick={() => {
            void coverage.refetch();
          }}
        >
          Refresh calendar coverage
        </button>
        <a
          href="https://www.nseindia.in/resources/exchange-communication-holidays"
          target="_blank"
          rel="noreferrer"
        >
          Official NSE holidays
        </a>
      </div>
      <h3 className="oc-cal-subhead">Reported calendar-related job issues</h3>
      {affected.length === 0 ? (
        <p className="oc-muted">No matching calendar exceptions in the current operations alerts.</p>
      ) : (
        <ul className="oc-list">
          {affected.map((a, i) => (
            <li key={`${a.source}-${i}`}>
              <strong>{a.title}</strong>
              <p className="oc-muted oc-wrap">{a.detail}</p>
            </li>
          ))}
        </ul>
      )}
      <p className="oc-muted">
        Recovery: verify official equity holidays and special sessions, update the configured calendar file,
        restart the backend, then rerun affected jobs. Never mark an incomplete year as covered.
      </p>
    </Panel>
  );
}

const HistoricalCoverageSchema = z.object({
  generatedAt: z.string(),
  source: z.string(),
  basis: z.string(),
  years: z.array(
    z.object({
      year: z.number(),
      expectedSessions: z.number().nullable(),
      observedSessions: z.number(),
      missingSessions: z.number(),
      unexpectedDates: z.number(),
      candleRows: z.number(),
      confirmedRows: z.number(),
      instruments: z.number(),
      status: z.string(),
    }),
  ),
});

function HistoricalCoveragePanel() {
  const [requested, setRequested] = useState(false);
  const q = useQuery({
    queryKey: ["operations", "historical-coverage"],
    queryFn: ({ signal }) =>
      getJson("/api/v1/operations/historical-coverage", HistoricalCoverageSchema, { signal }),
    enabled: requested,
    staleTime: 60_000,
    refetchOnWindowFocus: false,
    refetchOnReconnect: false,
  });
  const data = q.data;
  return (
    <Panel
      title="Historical daily candle coverage"
      meta="Development period · 2014–2019"
      className="oc-span-12"
    >
      <p className="oc-muted">
        Observed exchange sessions, not verified historical security completeness. Separate from backfill
        queue progress.
      </p>
      <button
        type="button"
        className="oc-link"
        disabled={q.isFetching}
        onClick={() => {
          if (!requested) setRequested(true);
          else void q.refetch();
        }}
      >
        {q.isFetching ? "Reading database…" : requested ? "Refresh coverage" : "Load coverage"}
      </button>
      {q.isError && <p className="oc-text-fail">Historical coverage unavailable: {q.error.message}</p>}
      {data && (
        <>
          <p className="oc-muted">
            {data.source} · {istWhen(data.generatedAt)} · {data.basis}
          </p>
          <div style={{ overflowX: "auto" }}>
            <table className="oc-table" aria-label="Historical daily candle coverage">
              <thead>
                <tr>
                  <th>Year</th>
                  <th>Expected sessions</th>
                  <th>Observed</th>
                  <th>Missing</th>
                  <th>Session coverage</th>
                  <th>Unexpected dates</th>
                  <th>Candle rows</th>
                  <th>History confirmed</th>
                  <th>Instruments</th>
                </tr>
              </thead>
              <tbody>
                {data.years.map((y) => (
                  <tr key={y.year}>
                    <td>{y.year}</td>
                    <td>{y.expectedSessions ?? "Unverified"}</td>
                    <td>{fmt(y.observedSessions)}</td>
                    <td>{y.expectedSessions === null ? "—" : fmt(y.missingSessions)}</td>
                    <td>
                      {y.expectedSessions && y.expectedSessions > 0
                        ? ((100 * y.observedSessions) / y.expectedSessions).toFixed(2) + "%"
                        : "Unverified"}
                    </td>
                    <td>{y.expectedSessions === null ? "—" : fmt(y.unexpectedDates)}</td>
                    <td>{fmt(y.candleRows)}</td>
                    <td>{fmt(y.confirmedRows)}</td>
                    <td>{fmt(y.instruments)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <p className="oc-muted">Historical eligibility and research certification remain unverified.</p>
        </>
      )}
    </Panel>
  );
}

export function OperationsCenterV2({ start = "Overview" }: { start?: Section }) {
  const [initial, setInitial] = useState("monitoring");
  function configure(id: string) {
    setInitial(id);
    setSection("Configuration");
  }
  const [section, setSection] = useState<Section>(start);
  const q = useOperationsOverview();
  const [selected, setSelected] = useState<string | null>(null);
  const [alertFilter, setAlertFilter] = useState<(typeof ALERT_FILTERS)[number]>("ALL");
  const explain = useOpsExplain();
  const pipelineRef = useRef<HTMLDivElement>(null);
  const explainJob = (job: string) => {
    setSelected(job);
    explain.mutate(job);
    pipelineRef.current?.scrollIntoView({ behavior: "smooth", block: "start" });
  };
  const o = q.data;
  const autoPick = o?.pipeline.find((s) => s.level === "FAIL")?.job ?? o?.pipeline[0]?.job ?? null;
  const step = o?.pipeline.find((s) => s.job === (selected ?? autoPick));
  const alerts = o ? o.alerts.filter((a) => alertFilter === "ALL" || a.level === alertFilter) : [];

  return (
    <div className="oc">
      <header className="oc-top">
        <div>
          <div className="oc-crumb">AURATRADE / OPERATIONS</div>
          <h1>Operations Center</h1>
          <div className="opsLinks">
            <Link to="/v2/dashboard">Data health &amp; jobs</Link>
            <Link to="/v2/operations/intelligence-trace">Event intelligence trace</Link>
          </div>
        </div>
        {o && (
          <div className="oc-top-meta">
            <span className={`oc-pill oc-pill-${o.status.toLowerCase()}`}>{o.status}</span>
            <span className="oc-muted">Refreshes every {o.counts.runningNow > 0 ? "10" : "30"} s</span>
          </div>
        )}
      </header>

      <nav className="opsSections" aria-label="Operations views">
        {sections.map((item) => (
          <button
            key={item}
            aria-pressed={section === item}
            onClick={() => {
              if (item === section) return;
              const draft = document.querySelector('form[data-config-draft="true"]');
              if (
                section === "Configuration" &&
                draft &&
                (draft.getAttribute("aria-busy") === "true" ||
                  !window.confirm("Discard your unpublished settings and leave Configuration?"))
              )
                return;
              setInitial("monitoring");
              setSection(item);
            }}
          >
            {item}
          </button>
        ))}
      </nav>
      {section === "Administration" ? (
        <AdministrationPanel />
      ) : section !== "Overview" ? (
        <>
          <OverviewExplorer
            configure={configure}
            openJobs={() => {
              setSection("Jobs & audit");
            }}
            initial={initial}
            section={section}
          />
          {section === "Data sources" && (
            <div className="oc-grid">
              <IntelligenceFeedsPanel configure={configure} />
              <HistoricalCoveragePanel />
              <SourceAvailabilityPanel />
              <IndiaCpiPanel />
            </div>
          )}
        </>
      ) : (
        <>
          {q.isPending && <p className="oc-muted">Loading operations…</p>}
          {q.isError &&
            (q.error instanceof ApiError && q.error.status === 404 ? (
              <>
                <p className="oc-muted">
                  The full overview is disabled here. Review job status below, or open Data sources for feed
                  health and Reliability for runtime trends.
                </p>
                <JobsDashboardPanel />
                <div className="oc-grid">
                  <IntelligenceFeedsPanel configure={configure} />
                  <SourceAvailabilityPanel />
                  <IndiaCpiPanel />
                </div>
              </>
            ) : (
              <p className="oc-text-fail">Operations overview unavailable: {q.error.message}</p>
            ))}

          {o && (
            <div className="oc-grid">
              <StatusBlock o={o} />
              <Kpis o={o} />
              <TradingCalendarHealth overview={o} />
              <HistoricalCoveragePanel />
              <RealtimeDiagnosticsPanel />
              <IntelligenceLatencyPanel />
              <Panel title="End-of-day intelligence" className="oc-span-12">
                <EodIntelligenceReport />
              </Panel>
              <IntelligenceFeedsPanel configure={configure} />
              <InstrumentNewsPanel />
              <IntelligencePublicationPanel />
              <SpecialistValidationPanel />
              <IndiaCpiPanel />
              <SpecialistReviewPanel />
              <SourceAvailabilityPanel />

              <Panel
                title="Nightly pipeline"
                meta={`Each step waits for the one before · session ${o.day} · times IST`}
                className="oc-span-12"
              >
                <div ref={pipelineRef}>
                  <Pipeline steps={o.pipeline} selected={step?.job ?? null} onSelect={setSelected} />
                  {step && (
                    <Inspector
                      step={step}
                      explain={explain}
                      executionOn={o.services.find((s) => s.name === "Job scheduler")?.level !== "OFF"}
                    />
                  )}
                </div>
              </Panel>

              <Panel title="Active jobs" meta={`${o.counts.runningNow} running`} className="oc-span-5">
                <table className="oc-table" aria-label="Active jobs">
                  <thead>
                    <tr>
                      <th>Job</th>
                      <th>State</th>
                      <th>Progress</th>
                      <th>Started</th>
                    </tr>
                  </thead>
                  <tbody>
                    {o.active.map((a) => (
                      <tr key={`${a.kind}-${a.name}`}>
                        <td>
                          <span className="oc-mono">{a.name}</span>
                          <div className="oc-muted oc-clip" title={a.detail ?? undefined}>
                            {a.detail}
                          </div>
                        </td>
                        <td>
                          <Dot level={a.status === "RUNNING" || a.status === "QUEUED" ? "INFO" : a.level} />{" "}
                          {a.status}
                        </td>
                        <td>
                          {a.progress?.measurable && a.progress.percent !== null ? (
                            <div className="oc-progress">
                              <div
                                className="oc-bar"
                                role="progressbar"
                                aria-label={`Progress of ${a.name}`}
                                aria-valuemin={0}
                                aria-valuemax={100}
                                aria-valuenow={Math.round(a.progress.percent)}
                              >
                                <div style={{ width: `${Math.min(100, a.progress.percent)}%` }} />
                              </div>
                              <span className="oc-muted">
                                {a.progress.percent.toFixed(1)}%
                                {a.progress.estimatedFinish && (
                                  <> · done {relative(a.progress.estimatedFinish)}</>
                                )}
                              </span>
                            </div>
                          ) : (
                            <span className="oc-muted">{a.status === "RUNNING" ? "not measured" : "—"}</span>
                          )}
                        </td>
                        <td className="oc-nowrap">
                          {istWhen(a.startedAt)}
                          <div className="oc-muted">{duration(a.seconds)}</div>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </Panel>

              <Panel title="Alerts" meta={`${o.alerts.length} open`} className="oc-span-4">
                <div className="oc-filters" role="group" aria-label="Filter alerts">
                  {ALERT_FILTERS.map((f) => (
                    <button
                      key={f}
                      type="button"
                      className={alertFilter === f ? "oc-chip oc-chip-on" : "oc-chip"}
                      aria-pressed={alertFilter === f}
                      onClick={() => {
                        setAlertFilter(f);
                      }}
                    >
                      {f} {f === "ALL" ? o.alerts.length : o.alerts.filter((a) => a.level === f).length}
                    </button>
                  ))}
                </div>
                {alerts.length === 0 ? (
                  <p className="oc-muted">Nothing to look at.</p>
                ) : (
                  <ul className="oc-list" aria-label="Alerts list">
                    {alerts.map((a, i) => (
                      <li key={`${a.title}-${i}`} className={`oc-alert oc-border-${a.level.toLowerCase()}`}>
                        <div className="oc-alert-head">
                          <span className={`oc-lvl oc-text-${a.level.toLowerCase()}`}>
                            {LEVEL_WORD[a.level]}
                          </span>
                          <strong>{a.title}</strong>
                        </div>
                        {a.detail && <div className="oc-muted oc-mono oc-wrap">{a.detail}</div>}
                        {a.at && <div className="oc-muted">{istWhen(a.at)}</div>}
                        {o.pipeline.some((p) => p.job === a.source) && (
                          <button
                            type="button"
                            className="oc-link"
                            disabled={explain.isPending}
                            onClick={() => {
                              explainJob(a.source);
                            }}
                          >
                            Explain {a.source}
                          </button>
                        )}
                      </li>
                    ))}
                  </ul>
                )}
              </Panel>

              <Panel title="Checks" meta={`${o.checksOk} of ${o.checksTotal} fine`} className="oc-span-3">
                <ul className="oc-list oc-checks" aria-label="Checks list">
                  {o.checks.map((c) => (
                    <li key={c.name} title={c.detail ?? undefined}>
                      <Dot level={c.level} />
                      <span className="oc-mono">{c.name}</span>
                      <span className={`oc-check-lvl oc-text-${c.level.toLowerCase()}`}>
                        {LEVEL_WORD[c.level]}
                      </span>
                    </li>
                  ))}
                </ul>
              </Panel>

              <Panel title="Timeline" meta={`Today, ${o.day}`} className="oc-span-4">
                {o.timeline.length === 0 ? (
                  <p className="oc-muted">No run yet today.</p>
                ) : (
                  <ol className="oc-timeline" aria-label="Today's events">
                    {o.timeline.map((e, i) => (
                      <li key={`${e.at ?? ""}-${i}`}>
                        <span className="oc-mono oc-muted oc-time">
                          {e.at ? istWhen(e.at).replace(" IST", "") : "—"}
                        </span>
                        <Dot level={e.level} />
                        <span className="oc-wrap">{e.text}</span>
                      </li>
                    ))}
                  </ol>
                )}
              </Panel>

              <Panel
                title="Resources"
                meta={`Last ${Math.round(((o.resources[0]?.series.length ?? 0) * (o.resources[0]?.sampleSeconds ?? 30)) / 60)} min · this process`}
                className="oc-span-5"
              >
                <ul className="oc-list oc-resources" aria-label="Resources list">
                  {o.resources.map((r) => (
                    <li key={r.name}>
                      <div>
                        <span className="oc-label">{r.name}</span>
                        <div className="oc-res-value">{resourceValue(r)}</div>
                      </div>
                      <Sparkline r={r} />
                    </li>
                  ))}
                </ul>
              </Panel>

              <Panel title="Services" meta={`${o.services.length} watched`} className="oc-span-3">
                <ul className="oc-list oc-services" aria-label="Services list">
                  {o.services.map((s) => (
                    <li key={s.name}>
                      <Dot level={s.level} />
                      <div>
                        <div>{s.name}</div>
                        <div className="oc-muted">
                          {s.state}
                          {s.detail && <> · {s.detail}</>}
                        </div>
                      </div>
                    </li>
                  ))}
                </ul>
              </Panel>

              <Panel
                title="Ops copilot"
                meta="Local model · reads this page's facts · read-only"
                className="oc-span-12"
              >
                <OpsCopilotPanel />
              </Panel>

              <footer className="oc-span-12 oc-notes">
                {o.notes.map((n) => (
                  <span key={n}>{n}</span>
                ))}
              </footer>
            </div>
          )}
        </>
      )}
    </div>
  );
}
