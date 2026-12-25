import { useQuery } from "@tanstack/react-query";
import { z } from "zod";
import { ApiError, getJson } from "@/api/client";
import { useMe, useOperationsOverview } from "@/api/queries";
import type { OperationsOverview } from "@/api/schemas";
import { fmt } from "./jobs-format";
import { Dot } from "./OperationsHome";

type Resource = OperationsOverview["resources"][number];

/** The overview these panels read; some servers have none. */
function useOverview() {
  const q = useOperationsOverview();
  const problem = q.isPending ? (
    <p className="oc-muted">Loading…</p>
  ) : !q.data ? (
    <p className="oc-text-warn">
      {q.error instanceof ApiError && q.error.status === 404
        ? "This server does not report these facts."
        : "These facts are unavailable now."}
    </p>
  ) : null;
  return { o: q.data, problem };
}

export function Services() {
  const { o, problem } = useOverview();
  if (!o) return problem;
  return (
    <>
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
    </>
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

export function Resources() {
  const { o, problem } = useOverview();
  if (!o) return problem;
  const first = o.resources[0];
  return (
    <>
      <p className="oc-muted">
        The last {Math.round(((first?.series.length ?? 0) * (first?.sampleSeconds ?? 30)) / 60)} minutes of
        this server.
      </p>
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
    </>
  );
}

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

export function RealtimeDelivery() {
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
    <>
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
    </>
  );
}
