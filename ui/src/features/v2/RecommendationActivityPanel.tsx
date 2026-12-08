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

export function RecommendationActivityPanel() {
  const [selected, setSelected] = useState<number | null>(null);
  const activity = useQuery({
    queryKey: ["recommendation-activity"],
    queryFn: ({ signal }) => getJson("/api/v1/recommendations/activity", activitySchema, { signal }),
    refetchInterval: 15000,
  });
  const history = useQuery({
    queryKey: ["recommendation-history", selected],
    queryFn: ({ signal }) =>
      getJson("/api/v1/recommendations/" + String(selected) + "/history", historySchema, { signal }),
    enabled: selected !== null,
  });
  return (
    <section className="oc-panel" aria-label="Recommendation activity">
      <header className="oc-panel-head">
        <h2>Recommendation lifecycle</h2>
        <span className="oc-meta">RESEARCH ONLY · Latest 100 events</span>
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
