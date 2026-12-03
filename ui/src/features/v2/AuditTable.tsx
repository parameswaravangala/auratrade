import type { AuditEntry } from "@/api/schemas";
import { istDayMonth, istHm } from "@/lib/time";

/** Audit rows (ADR 0079): when, who, what, on which target, and the recorded details. */
export function AuditTable({ entries, label }: { entries: AuditEntry[]; label: string }) {
  if (entries.length === 0) return <p className="dd-note">Nothing recorded yet.</p>;
  return (
    <div className="oc-scroll">
      <table className="dd-table" aria-label={label}>
        <thead>
          <tr>
            <th>When</th>
            <th>Who</th>
            <th>What</th>
            <th>Target</th>
            <th>Details</th>
          </tr>
        </thead>
        <tbody>
          {entries.map((e) => (
            <tr key={e.id}>
              <td className="dd-muted">
                {istDayMonth(new Date(e.at))} {istHm(new Date(e.at))}
              </td>
              <td>{e.actor}</td>
              <td>{humanise(e.action)}</td>
              <td>
                {e.targetType.toLowerCase().replace("_", " ")}
                {e.targetId ? ` #${e.targetId}` : ""}
              </td>
              <td className="dd-muted">{summary(e.details)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

function humanise(action: string): string {
  const s = action.toLowerCase().replaceAll("_", " ");
  return s.charAt(0).toUpperCase() + s.slice(1);
}

function summary(details: Record<string, unknown>): string {
  return Object.entries(details)
    .filter(([, v]) => v !== null && v !== "")
    .map(
      ([k, v]) =>
        `${k}: ${typeof v === "object" ? JSON.stringify(v) : String(v as string | number | boolean)}`,
    )
    .join(" · ");
}
