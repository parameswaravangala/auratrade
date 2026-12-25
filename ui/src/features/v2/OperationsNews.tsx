import { Link } from "@tanstack/react-router";
import { useState } from "react";
import {
  useInstrumentNews,
  useIntelligenceLatency,
  useIntelligencePublication,
  useOperatorReviewQueue,
  useSpecialistValidation,
  useValidatedIntelligenceReleases,
  type OperatorReviewDecision,
  type OperatorReviewDraft,
} from "@/api/queries";
import { istWhen, relative } from "./jobs-format";

const LATENCY_STAGE: Record<string, string> = {
  PUBLICATION_TO_DETECTION: "Publication to detection",
  AVAILABILITY_TO_DETECTION: "Availability to detection",
  DETECTION_TO_RECORDED: "Detection to evidence recorded",
  INGESTION_TO_RECORDED: "Ingestion to evidence recorded",
};

export function NewsSpeed() {
  const latency = useIntelligenceLatency();
  const rows = latency.data ?? [];
  const lag = (value: number | null) => (value === null ? "—" : `${value.toFixed(1)} ms`);

  return (
    <>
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
    </>
  );
}

export function ShareNews() {
  const news = useInstrumentNews();
  return (
    <>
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
    </>
  );
}

export function NewsValidation() {
  const { status, update } = useSpecialistValidation();
  const data = status.data;

  return (
    <>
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
    </>
  );
}

export function NewsPublication() {
  const { mode, previews, update } = useIntelligencePublication();
  const { recent } = useValidatedIntelligenceReleases();
  const provisional = mode.data?.mode === "PROVISIONAL";
  return (
    <>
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
    </>
  );
}

export function NewsReview() {
  const { queue, action, reprocess } = useOperatorReviewQueue();
  const decisionLabel = { APPROVED: "Approved", REJECTED: "Rejected", RETURNED: "Returned" };
  return (
    <>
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
    </>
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
