import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { z } from "zod";
import { ApiError, getJson } from "@/api/client";
import { istDate } from "@/lib/time";
import { istWhen } from "./jobs-format";
import { SwingShadowReplayPanel } from "./SwingShadowReplayPanel";

const eodLatencyStageNames = {
  EVENT_RELEASE_TO_RECOMMENDATION: "Validated release to recommendation",
  RECOMMENDATION_TO_INBOX: "Recommendation to first recorded inbox delivery",
} as const;

const eodLatencyReport = z.object({
  reportId: z.number(),
  observedThrough: z.string(),
  strategies: z.array(
    z.object({
      strategyId: z.string(),
      strategyVersion: z.string(),
      evaluationStatus: z.string(),
      published: z.number(),
      unpublished: z.number(),
    }),
  ),
  stages: z.array(
    z.object({
      name: z.enum(["EVENT_RELEASE_TO_RECOMMENDATION", "RECOMMENDATION_TO_INBOX"]),
      samples: z.number(),
      missing: z.number(),
      invalid: z.number(),
      p50Ms: z.number().nullable(),
      p95Ms: z.number().nullable(),
      p99Ms: z.number().nullable(),
    }),
  ),
});

const eodCoverageReport = z.object({
  sources: z.array(
    z.object({
      source: z.string(),
      documentRevisions: z.number(),
      classifiedEvents: z.number(),
      assessedEvents: z.number(),
      quarantinedAtScreening: z.number(),
      recordedDuplicates: z.number(),
      highMaterialityEvents: z.number(),
      releasedEvents: z.number(),
      linkedEvents: z.number(),
    }),
  ),
});

function EodEventCoverage({ session }: { session: string }) {
  const query = useQuery({
    queryKey: ["operations", "eod-event-coverage", session],
    queryFn: ({ signal }) =>
      getJson(
        "/api/v1/operations/intelligence/eod-report/coverage?session=" + encodeURIComponent(session),
        eodCoverageReport,
        { signal },
      ),
    retry: false,
  });
  if (query.isPending) return <p className="oc-muted">Loading source activity…</p>;
  if (query.isError) return <p className="oc-text-warn">Source activity is unavailable.</p>;
  if (query.data.sources.length === 0) {
    return <p className="oc-muted">No source activity was recorded for this session.</p>;
  }
  return (
    <table className="oc-table" aria-label="End-of-day source activity">
      <caption>
        Documents and events observed by session end, plus repeat deliveries recorded on this date
      </caption>
      <thead>
        <tr>
          <th scope="col">Source</th>
          <th scope="col">Document revisions</th>
          <th scope="col">Classified</th>
          <th scope="col">Assessed</th>
          <th scope="col">Quarantined at screening</th>
          <th scope="col">Recorded duplicates</th>
          <th scope="col">High materiality</th>
          <th scope="col">Released</th>
          <th scope="col">Linked to EOD recommendations</th>
        </tr>
      </thead>
      <tbody>
        {query.data.sources.map((source) => (
          <tr key={source.source}>
            <th scope="row">{source.source}</th>
            <td>{source.documentRevisions}</td>
            <td>{source.classifiedEvents}</td>
            <td>{source.assessedEvents}</td>
            <td>{source.quarantinedAtScreening}</td>
            <td>{source.recordedDuplicates}</td>
            <td>{source.highMaterialityEvents}</td>
            <td>{source.releasedEvents}</td>
            <td>{source.linkedEvents}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

const qualifiedCoverage = z.object({
  sources: z.array(
    z.object({
      source: z.string(),
      references: z.number(),
      outcomes: z.object({
        ON_TIME: z.number().optional(),
        LATE: z.number().optional(),
        MISSING: z.number().optional(),
        NOT_DUE: z.number().optional(),
        TIMING_UNKNOWN: z.number().optional(),
      }),
    }),
  ),
});

function EodQualifiedCoverage({ session }: { session: string }) {
  const query = useQuery({
    queryKey: ["operations", "eod-qualified-coverage", session],
    queryFn: ({ signal }) =>
      getJson(
        "/api/v1/operations/intelligence/eod-report/qualified-coverage?session=" +
          encodeURIComponent(session),
        qualifiedCoverage,
        { signal },
      ),
    retry: false,
  });
  if (query.isPending) return <p className="oc-muted">Loading independently verified coverage…</p>;
  if (query.isError) return <p className="oc-text-warn">Independent coverage is unavailable.</p>;
  if (query.data.sources.length === 0) {
    return (
      <p className="oc-muted">No independently qualified reference events are recorded for this date.</p>
    );
  }

  return (
    <table className="oc-table" aria-label="Independently qualified source coverage">
      <caption>Coverage against independently qualified reference events</caption>
      <thead>
        <tr>
          <th scope="col">Source</th>
          <th scope="col">Expected</th>
          <th scope="col">On time</th>
          <th scope="col">Late</th>
          <th scope="col">Missed</th>
          <th scope="col">Awaiting deadline</th>
          <th scope="col">Timing unknown</th>
        </tr>
      </thead>
      <tbody>
        {query.data.sources.map((row) => (
          <tr key={row.source}>
            <th scope="row">{row.source}</th>
            <td>{row.references}</td>
            <td>{row.outcomes.ON_TIME ?? 0}</td>
            <td>{row.outcomes.LATE ?? 0}</td>
            <td>{row.outcomes.MISSING ?? 0}</td>
            <td>{row.outcomes.NOT_DUE ?? 0}</td>
            <td>{row.outcomes.TIMING_UNKNOWN ?? 0}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

const eodExecutionPlans = z.array(
  z.object({
    runId: z.number(),
    instrumentId: z.number(),
    strategyId: z.string(),
    symbol: z.string(),
    accountId: z.number().nullable(),
    orderId: z.number().nullable(),
    orderStatus: z.string().nullable(),
    statusNote: z.string().nullable(),
    fillPrice: z.number().nullable(),
    filledAt: z.string().nullable(),
    openShares: z.number().nullable(),
    linkedExitShares: z.number(),
    linkedRealizedPnl: z.number().nullable(),
    markSession: z.string().nullable(),
    markPrice: z.number().nullable(),
    openMarkedPnl: z.number().nullable(),
    shadowEntry: z.string().nullable(),
    shadowExit: z.string().nullable(),
  }),
);

function EodExecutionOutcomes({ session }: { session: string }) {
  const query = useQuery({
    queryKey: ["operations", "eod-execution", session],
    queryFn: ({ signal }) =>
      getJson(
        "/api/v1/operations/intelligence/eod-report/execution?session=" + encodeURIComponent(session),
        eodExecutionPlans,
        { signal },
      ),
    retry: false,
  });
  const money = (value: number) => value.toLocaleString("en-IN", { style: "currency", currency: "INR" });

  if (query.isPending) return <p className="oc-muted">Loading execution evidence…</p>;
  if (query.isError) return <p className="oc-text-warn">Execution evidence is unavailable.</p>;
  if (query.data.length === 0)
    return <p className="oc-muted">No evaluated plans are recorded for this report.</p>;

  return (
    <details>
      <summary>Paper and simulated outcomes ({query.data.length})</summary>
      <table className="oc-table" aria-label="Paper and simulated outcomes">
        <caption>Current evidence for plans recorded in the selected session</caption>
        <thead>
          <tr>
            <th scope="col">Plan</th>
            <th scope="col">Paper entry</th>
            <th scope="col">Linked exits</th>
            <th scope="col">Open position and close mark</th>
            <th scope="col">Simulated entry / exit</th>
          </tr>
        </thead>
        <tbody>
          {query.data.map((plan) => (
            <tr key={JSON.stringify([plan.runId, plan.instrumentId, plan.orderId])}>
              <th scope="row">
                {plan.symbol}
                <div>
                  {plan.strategyId} · Run {plan.runId}
                </div>
              </th>
              <td>
                {plan.orderStatus?.replaceAll("_", " ") ?? "No linked paper order"}
                {plan.orderId !== null && (
                  <div>
                    Order #{plan.orderId} · Account #{plan.accountId}
                  </div>
                )}
                {plan.fillPrice !== null && (
                  <div>
                    {money(plan.fillPrice)} · {istWhen(plan.filledAt)}
                  </div>
                )}
                {plan.statusNote && <div>{plan.statusNote}</div>}
              </td>
              <td>
                {plan.linkedExitShares > 0 ? (
                  <>
                    {plan.linkedExitShares} shares · Realized{" "}
                    {plan.linkedRealizedPnl === null ? "unavailable" : money(plan.linkedRealizedPnl)}
                  </>
                ) : (
                  "No linked exit"
                )}
              </td>
              <td>
                {plan.openShares === null ? "—" : <div>{plan.openShares} shares</div>}
                {plan.markPrice !== null && (
                  <div>
                    Close {money(plan.markPrice)} · {plan.markSession}
                  </div>
                )}
                {plan.openMarkedPnl !== null && <div>Unrealized {money(plan.openMarkedPnl)}</div>}
              </td>
              <td>
                {plan.shadowEntry?.replaceAll("_", " ") ?? "Unavailable"} /{" "}
                {plan.shadowExit?.replaceAll("_", " ") ?? "Unavailable"}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </details>
  );
}

export function EodIntelligenceReport() {
  const today = istDate(new Date());
  const [session, setSession] = useState(today);
  const query = useQuery({
    queryKey: ["operations", "eod-report-latency", session],
    queryFn: ({ signal }) =>
      getJson(
        "/api/v1/operations/intelligence/eod-report/latency?session=" + encodeURIComponent(session),
        eodLatencyReport,
        { signal },
      ),
    enabled: Boolean(session) && session <= today,
    retry: false,
  });
  const lag = (value: number | null) => (value === null ? "—" : value.toFixed(1));

  return (
    <>
      <label>
        Session date (IST){" "}
        <input
          type="date"
          max={today}
          value={session}
          onChange={(event) => {
            setSession(event.target.value);
          }}
        />
      </label>
      {session && session <= today && <EodEventCoverage session={session} />}
      {session && session <= today && <EodQualifiedCoverage session={session} />}
      {session && session <= today && <EodExecutionOutcomes session={session} />}
      {session && session <= today && <SwingShadowReplayPanel key={session} session={session} />}
      {session && session <= today && query.isPending && <p className="oc-muted">Loading session timing…</p>}
      {query.isError && (
        <p className="oc-muted" role="status">
          {query.error instanceof ApiError && query.error.status === 404
            ? "No end-of-day recommendation report for this session."
            : "End-of-day recommendation timing is unavailable."}
        </p>
      )}
      {query.data && (
        <>
          <p className="oc-muted">
            Report #{query.data.reportId} · Observed through {istWhen(query.data.observedThrough)}
          </p>
          {query.data.strategies.length > 0 && (
            <table className="oc-table" aria-label="End-of-day event evaluations by strategy">
              <caption>Event evaluations by strategy version</caption>
              <thead>
                <tr>
                  <th scope="col">Strategy</th>
                  <th scope="col">Version</th>
                  <th scope="col">Evaluation result</th>
                  <th scope="col">Published</th>
                  <th scope="col">Unpublished</th>
                </tr>
              </thead>
              <tbody>
                {query.data.strategies.map((strategy) => (
                  <tr
                    key={JSON.stringify([
                      strategy.strategyId,
                      strategy.strategyVersion,
                      strategy.evaluationStatus,
                    ])}
                  >
                    <th scope="row">{strategy.strategyId}</th>
                    <td>{strategy.strategyVersion}</td>
                    <td>{strategy.evaluationStatus.replaceAll("_", " ")}</td>
                    <td>{strategy.published}</td>
                    <td>{strategy.unpublished}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
          <table className="oc-table" aria-label="End-of-day recommendation timing">
            <thead>
              <tr>
                <th scope="col">Stage</th>
                <th scope="col">Samples</th>
                <th scope="col">Missing</th>
                <th scope="col">Invalid</th>
                <th scope="col">P50 (ms)</th>
                <th scope="col">P95 (ms)</th>
                <th scope="col">P99 (ms)</th>
              </tr>
            </thead>
            <tbody>
              {query.data.stages.map((stage) => (
                <tr key={stage.name}>
                  <th scope="row">{eodLatencyStageNames[stage.name]}</th>
                  <td>{stage.samples}</td>
                  <td>{stage.missing}</td>
                  <td>{stage.invalid}</td>
                  <td>{lag(stage.p50Ms)}</td>
                  <td>{lag(stage.p95Ms)}</td>
                  <td>{lag(stage.p99Ms)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </>
      )}
    </>
  );
}
