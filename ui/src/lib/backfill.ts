import type { BackfillStatus, JobRun } from "@/api/schemas";

/** Progress of one interval's backfill (ADR 0018, 0076), summed over its requests. Display only. */
export interface BackfillProgress {
  interval: string;
  requests: number;
  requestsFinished: number;
  done: number;
  failed: number;
  pending: number;
  candlesStored: number;
  /** Oldest and newest dates the requests cover. */
  from: string;
  to: string;
  /** The open request worked on now (lowest id), or null when none is open. */
  current: BackfillStatus | null;
  firstFailures: string[];
}

/**
 * Groups requests into sets created together (consecutive ids with the same interval, such as the
 * monthly requests of one intraday backfill) and keeps the sets with open work, intraday first.
 * Older finished requests of the same interval are not part of the set. Cancelled requests are
 * left out.
 */
export function backfillProgress(requests: BackfillStatus[]): BackfillProgress[] {
  const sorted = requests
    .filter((r) => r.status !== "CANCELLED")
    .slice()
    .sort((a, b) => a.id - b.id);
  const sets: BackfillStatus[][] = [];
  for (const r of sorted) {
    const last = sets.at(-1);
    if (last && last.at(-1)?.interval === r.interval) last.push(r);
    else sets.push([r]);
  }
  const out: BackfillProgress[] = [];
  for (const rs of sets) {
    const interval = rs[0]?.interval ?? "";
    const open = rs.filter((r) => r.status === "PENDING");
    if (open.length === 0) continue;
    const sum = (f: (r: BackfillStatus) => number) => rs.reduce((a, r) => a + f(r), 0);
    out.push({
      interval,
      requests: rs.length,
      requestsFinished: rs.length - open.length,
      done: sum((r) => r.done),
      failed: sum((r) => r.failed),
      pending: sum((r) => r.pending),
      candlesStored: sum((r) => r.candlesStored),
      from: rs.map((r) => r.from).reduce((a, b) => (a < b ? a : b)),
      to: rs.map((r) => r.to).reduce((a, b) => (a > b ? a : b)),
      current: open.reduce((a, b) => (a.id < b.id ? a : b)),
      firstFailures: rs.flatMap((r) => r.firstFailures).slice(0, 5),
    });
  }
  return out.sort((a, b) => Number(a.interval === "DAY") - Number(b.interval === "DAY"));
}

/**
 * Items the backfill job finished per hour, from backfill runs that finished in the window before
 * {@code now}: their items over the time from the first run's start to the last run's finish (at
 * least 15 minutes, the job's schedule). Null when no run finished in the window.
 */
export function backfillItemsPerHour(runs: JobRun[], now: Date, windowHours = 2): number | null {
  const since = now.getTime() - windowHours * 3_600_000;
  const recent = runs.filter(
    (r) => r.jobName === "backfill" && r.finishedAt && new Date(r.finishedAt).getTime() >= since,
  );
  if (recent.length === 0) return null;
  const items = recent.reduce((a, r) => a + r.itemsOk + r.itemsFailed, 0);
  const start = Math.min(...recent.map((r) => new Date(r.startedAt).getTime()));
  const end = Math.max(...recent.map((r) => new Date(r.finishedAt ?? r.startedAt).getTime()));
  const hours = Math.max(end - start, 15 * 60_000) / 3_600_000;
  return items / hours;
}
