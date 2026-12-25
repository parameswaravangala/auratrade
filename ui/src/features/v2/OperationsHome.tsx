import { useState } from "react";
import { Link } from "@tanstack/react-router";
import { useRunJobNow, type useOpsExplain } from "@/api/queries";
import type { OperationsOverview, OpsLevel } from "@/api/schemas";
import { duration, fmt, istWhen, relative, statusWords } from "./jobs-format";
import { AnswerView } from "./OpsCopilotPanel";
import { useShowPanel } from "./OperationsPanels";
import { useLimits } from "./OperationsRecords";

type Overview = OperationsOverview;
type Step = Overview["pipeline"][number];
const LEVEL_WORD: Record<OpsLevel, string> = {
  OK: "Fine",
  INFO: "Note",
  WARN: "Warning",
  FAIL: "Failed",
  OFF: "Off",
};

export function Dot({ level }: { level: OpsLevel }) {
  return <span className={`oc-dot oc-${level.toLowerCase()}`} aria-hidden="true" />;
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
          checks fine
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
  const slow = useLimits().settings.pipelineMinutes * 60;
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
              {s.ranToday ? "Ran today" : "Not today"}
            </span>
            {(s.lastSeconds ?? 0) >= slow && <span className="oc-text-warn">Slower than your limit</span>}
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
          <Dot level={step.level} /> {statusWords(step.status)}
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

export type Explain = ReturnType<typeof useOpsExplain>;

export function PlatformStatus({ o, children }: { o: Overview; children: React.ReactNode }) {
  return (
    <>
      <div className="ops-status">
        <StatusBlock o={o} />
        <Kpis o={o} />
      </div>
      {children}
      <details className="ops-more">
        <summary>
          All checks ({o.checksOk} of {o.checksTotal} fine)
        </summary>
        <ul className="oc-list oc-checks" aria-label="Checks list">
          {o.checks.map((c) => (
            <li key={c.name} title={c.detail ?? undefined}>
              <Dot level={c.level} />
              <span className="oc-mono">{c.name}</span>
              <span className={`oc-check-lvl oc-text-${c.level.toLowerCase()}`}>{LEVEL_WORD[c.level]}</span>
            </li>
          ))}
        </ul>
      </details>
    </>
  );
}

const ALERT_FILTERS = ["ALL", "FAIL", "WARN", "INFO"] as const;

/** What the server reports as open now. */
export function Attention({
  o,
  explain,
  onExplain,
}: {
  o: Overview;
  explain: Explain;
  onExplain: (job: string) => void;
}) {
  const [alertFilter, setAlertFilter] = useState<(typeof ALERT_FILTERS)[number]>("ALL");
  const alerts = o.alerts.filter((a) => alertFilter === "ALL" || a.level === alertFilter);
  const showPanel = useShowPanel();
  return (
    <>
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
            {f === "ALL" ? "All" : LEVEL_WORD[f]}{" "}
            {f === "ALL" ? o.alerts.length : o.alerts.filter((a) => a.level === f).length}
          </button>
        ))}
      </div>
      {alerts.length === 0 ? (
        <p className="oc-muted">Nothing to look at.</p>
      ) : (
        <ul className="oc-list oc-alerts" aria-label="Alerts list">
          {alerts.map((a, i) => (
            <li key={`${a.title}-${i}`} className={`oc-alert oc-border-${a.level.toLowerCase()}`}>
              <div className="oc-alert-head">
                <span className={`oc-lvl oc-text-${a.level.toLowerCase()}`}>{LEVEL_WORD[a.level]}</span>
                <strong>{a.title}</strong>
              </div>
              {a.detail && <div className="oc-muted oc-mono oc-wrap">{a.detail}</div>}
              {a.at && <div className="oc-muted">{istWhen(a.at)}</div>}
              {a.source === "sources" && (
                <Link className="oc-link" to="/v2/operations" search={{ area: "data", panel: "sources" }}>
                  See data sources
                </Link>
              )}
              {o.pipeline.some((p) => p.job === a.source) && (
                <button
                  type="button"
                  className="oc-link"
                  disabled={explain.isPending}
                  onClick={() => {
                    onExplain(a.source);
                    showPanel("tonight");
                  }}
                >
                  Explain {a.source}
                </button>
              )}
            </li>
          ))}
        </ul>
      )}
    </>
  );
}

/** Tonight's chain of jobs, with the facts of the chosen step. */
export function Tonight({
  o,
  explain,
  selected,
  onSelect,
}: {
  o: Overview;
  explain: Explain;
  selected: string | null;
  onSelect: (job: string) => void;
}) {
  const pick = selected ?? o.pipeline.find((s) => s.level === "FAIL")?.job ?? o.pipeline[0]?.job;
  const step = o.pipeline.find((s) => s.job === pick);
  return (
    <>
      <Pipeline steps={o.pipeline} selected={step?.job ?? null} onSelect={onSelect} />
      {step && (
        <Inspector
          step={step}
          explain={explain}
          executionOn={o.services.find((s) => s.name === "Job scheduler")?.level !== "OFF"}
        />
      )}
    </>
  );
}

export function Today({ o }: { o: Overview }) {
  return (
    <>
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
    </>
  );
}
