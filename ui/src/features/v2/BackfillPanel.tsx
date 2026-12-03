import { Database } from "lucide-react";
import { useBackfills, useJobRuns } from "@/api/queries";
import { backfillItemsPerHour, backfillProgress, type BackfillProgress } from "@/lib/backfill";

const card = {
  padding: 18,
  border: "1px solid rgba(130,160,200,.2)",
  borderRadius: 14,
  background: "rgba(12,24,43,.72)",
} as const;

const INTERVAL_LABEL: Record<string, string> = {
  DAY: "Daily bars",
  MINUTE_1: "1-minute bars",
  MINUTE_5: "5-minute bars",
  MINUTE_15: "15-minute bars",
  HOUR_1: "Hourly bars",
};

function fmt(n: number) {
  return n.toLocaleString("en-IN");
}

function eta(pending: number, perHour: number | null): string {
  if (perHour === null || perHour <= 0) return "no finished run in the last 2 hours";
  const hours = pending / perHour;
  if (hours < 1) return `about ${Math.max(1, Math.round(hours * 60))} minutes`;
  return `about ${Math.round(hours)} hours at the recent pace`;
}

function Progress({ p, perHour }: { p: BackfillProgress; perHour: number | null }) {
  const total = p.done + p.failed + p.pending;
  const pct = total === 0 ? 0 : ((p.done + p.failed) / total) * 100;
  return (
    <div style={{ marginTop: 14 }} aria-label={`${p.interval} backfill`}>
      <div style={{ display: "flex", justifyContent: "space-between", gap: 12, flexWrap: "wrap" }}>
        <b style={{ fontSize: 14 }}>
          {INTERVAL_LABEL[p.interval] ?? p.interval} · {p.from} to {p.to}
        </b>
        <span style={{ fontSize: 12, color: "#9db0c8" }}>{pct.toFixed(1)}%</span>
      </div>
      <div
        role="progressbar"
        aria-valuemin={0}
        aria-valuemax={100}
        aria-valuenow={Math.round(pct)}
        style={{ height: 8, borderRadius: 8, background: "rgba(130,160,200,.15)", margin: "8px 0" }}
      >
        <div style={{ width: `${pct}%`, height: "100%", borderRadius: 8, background: "#65d8cb" }} />
      </div>
      <p style={{ color: "#9db0c8", fontSize: 13, margin: "6px 0" }}>
        Requests {p.requestsFinished} of {p.requests} finished · Items {fmt(p.done)} done, {fmt(p.failed)}{" "}
        failed, {fmt(p.pending)} pending · {fmt(p.candlesStored)} bars stored
      </p>
      {p.current && (
        <p style={{ color: "#9db0c8", fontSize: 12, margin: "4px 0" }}>
          Working on #{p.current.id} ({p.current.from} to {p.current.to}): {fmt(p.current.done)} done,{" "}
          {fmt(p.current.pending)} pending · Finish: {eta(p.pending, perHour)}
        </p>
      )}
      {p.firstFailures.length > 0 && (
        <ul style={{ color: "#ff9ca6", fontSize: 12, margin: "6px 0 0", paddingLeft: 18 }}>
          {p.firstFailures.map((f) => (
            <li key={f} title={f}>
              {f.length > 140 ? `${f.slice(0, 140)}…` : f}
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

/** Progress of open history backfills (ADR 0018, 0076), from GET /dev/marketdata/backfills. */
export function BackfillPanel() {
  const backfills = useBackfills(),
    runs = useJobRuns();
  const progress = backfills.data ? backfillProgress(backfills.data) : [];
  const perHour = runs.data ? backfillItemsPerHour(runs.data, new Date()) : null;
  return (
    <article style={{ ...card, marginBottom: 24 }}>
      <b>
        <Database size={16} style={{ display: "inline", verticalAlign: "middle", marginRight: 8 }} />
        History backfill
      </b>
      {backfills.isPending && <p style={{ color: "#9db0c8", fontSize: 13 }}>Loading backfills…</p>}
      {backfills.isError && <p style={{ color: "#ff9ca6", fontSize: 13 }}>Backfill status unavailable.</p>}
      {backfills.data && progress.length === 0 && (
        <p style={{ color: "#9db0c8", fontSize: 13 }}>No backfill is running.</p>
      )}
      {progress.map((p) => (
        <Progress key={p.current?.id ?? p.interval} p={p} perHour={perHour} />
      ))}
      {perHour !== null && progress.length > 0 && (
        <p style={{ color: "#8fa4be", fontSize: 11, marginTop: 10 }}>
          Pace: {fmt(Math.round(perHour))} items an hour across all backfills (runs of the last 2 hours).
          Daily requests go first. Refreshes every 30 s.
        </p>
      )}
    </article>
  );
}
