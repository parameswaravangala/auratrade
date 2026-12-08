import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { z } from "zod";
import { getJson } from "@/api/client";
import { istWhen } from "./jobs-format";

const activitySchema = z.array(
  z.object({
    id: z.number(),
    recommendationId: z.number(),
    revision: z.number(),
    symbol: z.string(),
    strategy: z.string(),
    version: z.string(),
    style: z.string(),
    state: z.string(),
    reason: z.string(),
    publishedAt: z.string(),
  }),
);
const historySchema = z.array(
  z.object({
    revision: z.number(),
    runId: z.number(),
    state: z.string(),
    reason: z.string(),
    observedAt: z.string(),
    publishedAt: z.string(),
    validUntil: z.string(),
    warningsJson: z.string(),
    lifecycleEvidenceJson: z.string(),
    marketEvidenceId: z.number().nullable(),
  }),
);

const impactSchema = z.array(
  z.object({
    revision: z.number(),
    traceId: z.string(),
    direction: z.string(),
    runId: z.number(),
    decisionAt: z.string(),
  }),
);

function ImpactReviewHistory({ id }: { id: number }) {
  const reviews = useQuery({
    queryKey: ["recommendation-history", id, "impact-reviews"],
    queryFn: ({ signal }) =>
      getJson(`/api/v1/recommendations/${String(id)}/impact-reviews`, impactSchema, { signal }),
    refetchInterval: 5000,
  });
  return (
    <section aria-label="Material news impact reviews">
      <h4>Material news impact reviews</h4>
      <p>Observed benchmark-adjusted reactions, not confirmed causation or trade instructions.</p>
      {reviews.isPending && <p role="status">Loading impact reviews…</p>}
      {reviews.isError && <p role="alert">Impact evidence unavailable.</p>}
      {reviews.isSuccess && reviews.data.length === 0 && <p>No material impact reviews recorded.</p>}
      <ul className="oc-list">
        {reviews.data?.map((review) => (
          <li key={`${String(review.revision)}:${review.traceId}:${review.direction}`}>
            <strong>
              {review.direction === "NEGATIVE" ? "Negative reaction · review risk" : "Positive reaction"}
            </strong>
            <p>
              Revision {review.revision} · Run #{review.runId} · {istWhen(review.decisionAt)}
            </p>
            <small>Event trace {review.traceId}</small>
          </li>
        ))}
      </ul>
    </section>
  );
}

const traceSchema = z.object({
  evaluationJson: z.string(),
  runJson: z.string(),
  strategyJson: z.string(),
  marketEvidenceJson: z.string().nullable(),
});

function prettyEvidence(value: string) {
  try {
    return JSON.stringify(JSON.parse(value), null, 2);
  } catch {
    return value;
  }
}

function DecisionTrace({ id, revision }: { id: number; revision: number }) {
  const [open, setOpen] = useState(false);
  const trace = useQuery({
    queryKey: ["recommendation-history", id, revision, "trace"],
    queryFn: ({ signal }) =>
      getJson(`/api/v1/recommendations/${String(id)}/revisions/${String(revision)}/trace`, traceSchema, {
        signal,
      }),
    enabled: open,
  });
  return (
    <div>
      <button
        type="button"
        className="oc-btn"
        onClick={() => {
          setOpen(!open);
        }}
      >
        {open ? "Hide decision trace" : "Inspect decision trace"}
      </button>
      {open && (
        <section aria-label="Stored strategy decision trace">
          {trace.isPending && <p role="status">Loading stored decision trace…</p>}
          {trace.isError && <p role="alert">Decision trace unavailable.</p>}
          {trace.data && (
            <>
              <h4>Strategy version and parameters</h4>
              <pre>{prettyEvidence(trace.data.strategyJson)}</pre>
              <h4>Run provenance, coverage and regime references</h4>
              <pre>{prettyEvidence(trace.data.runJson)}</pre>
              <h4>Evaluation, conditions and trade plan</h4>
              <pre>{prettyEvidence(trace.data.evaluationJson)}</pre>
              <h4>Lifecycle market evidence</h4>
              <pre>
                {trace.data.marketEvidenceJson
                  ? prettyEvidence(trace.data.marketEvidenceJson)
                  : "No linked market observation recorded."}
              </pre>
            </>
          )}
        </section>
      )}
    </div>
  );
}

export function RecommendationActivityPanel({ simulation = false }: { simulation?: boolean }) {
  const [selected, setSelected] = useState<number | null>(() => {
    if (simulation) return null;
    const raw = new URLSearchParams(window.location.search).get("recommendation");
    const id = raw === null ? NaN : Number(raw);
    return Number.isSafeInteger(id) && id > 0 ? id : null;
  });
  const activity = useQuery({
    queryKey: ["recommendation-activity"],
    queryFn: ({ signal }) => getJson("/api/v1/recommendations/activity", activitySchema, { signal }),
    refetchInterval: simulation ? 1000 : 15000,
  });
  const history = useQuery({
    queryKey: ["recommendation-history", selected],
    queryFn: ({ signal }) =>
      getJson("/api/v1/recommendations/" + String(selected) + "/history", historySchema, { signal }),
    enabled: selected !== null,
    refetchInterval: simulation ? 1000 : 5000,
  });
  return (
    <section className="oc-panel" aria-label="Recommendation activity">
      <header className="oc-panel-head">
        <h2>Recommendation lifecycle</h2>
        <span className="oc-meta">
          {simulation ? "HISTORICAL REPLAY · RESEARCH ONLY" : "RESEARCH ONLY"} · Latest 100 events
        </span>
      </header>
      <div className="oc-panel-body">
        {activity.isPending && <p role="status">Loading recommendation events…</p>}
        {activity.isError && <p role="alert">Recommendation activity unavailable.</p>}
        {activity.data?.length === 0 && <p>No recommendation revisions recorded.</p>}
        <ul className="oc-list">
          {activity.data?.map((event) => (
            <li key={event.id} className="oc-alert">
              <strong>
                {event.symbol} · {event.state}
              </strong>
              <p>
                {event.strategy} / {event.version} · {event.style} · {event.reason}
              </p>
              <p>{istWhen(event.publishedAt)}</p>
              <button
                className="oc-btn"
                type="button"
                onClick={() => {
                  setSelected(event.recommendationId);
                }}
              >
                View revision history
              </button>
            </li>
          ))}
        </ul>
        {selected !== null && (
          <section aria-label="Recommendation decision history">
            <h3>Recommendation #{selected}</h3>
            <ImpactReviewHistory id={selected} />
            {history.isPending && <p role="status">Loading decision evidence…</p>}
            {history.isError && <p role="alert">Decision evidence unavailable.</p>}
            {history.data?.map((revision) => (
              <article key={revision.revision} className="oc-alert">
                <strong>
                  Revision {revision.revision} · {revision.state}
                </strong>
                <p>
                  Run #{revision.runId} · {revision.reason}
                </p>
                <p>Observed {istWhen(revision.observedAt)}</p>
                <p>Published {istWhen(revision.publishedAt)}</p>
                <p>Valid until {istWhen(revision.validUntil)}</p>
                <p>Market evidence ID: {revision.marketEvidenceId ?? "Not recorded"}</p>
                <DecisionTrace id={selected} revision={revision.revision} />
                <details>
                  <summary>Stored lifecycle evidence and warnings</summary>
                  <pre>{revision.lifecycleEvidenceJson}</pre>
                  <pre>{revision.warningsJson}</pre>
                </details>
              </article>
            ))}
          </section>
        )}
      </div>
    </section>
  );
}
