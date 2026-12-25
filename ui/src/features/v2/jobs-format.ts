/** Display helpers for the jobs dashboard. Formatting only: every number comes from the backend. */
import type { JobStatusName } from "@/api/schemas";
import { istDayMonth, istHm, istDate } from "@/lib/time";

/** "45 s", "4 min 10 s", "2 h 05 min". */
export function duration(seconds: number | null | undefined): string {
  if (seconds === null || seconds === undefined) return "—";
  const s = Math.max(0, Math.round(seconds));
  if (s < 60) return `${s} s`;
  if (s < 3600) {
    const rest = s % 60;
    return rest === 0 ? `${Math.floor(s / 60)} min` : `${Math.floor(s / 60)} min ${rest} s`;
  }
  if (s >= 48 * 3600) {
    const d = Math.floor(s / 86400);
    const rh = Math.floor((s % 86400) / 3600);
    return rh === 0 ? `${d} days` : `${d} days ${rh} h`;
  }
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  return `${h} h ${String(m).padStart(2, "0")} min`;
}

/** A delay measured in milliseconds, in the unit a person would use. */
export function delay(ms: number | null | undefined): string {
  if (ms === null || ms === undefined) return "—";
  if (ms < 1000) return "under 1 s";
  return ms < 10_000 ? `${(ms / 1000).toFixed(1)} s` : duration(ms / 1000);
}

/** "19:30 IST" today, "04 Dec 19:30 IST" on another IST day. */
export function istWhen(iso: string | null | undefined, now: Date = new Date()): string {
  if (!iso) return "—";
  const d = new Date(iso);
  const sameDay = istDate(d) === istDate(now);
  return `${sameDay ? "" : `${istDayMonth(d)} `}${istHm(d)} IST`;
}

/** "in 2 h 05 min" or "4 min ago". */
export function relative(iso: string | null | undefined, now: Date = new Date()): string {
  if (!iso) return "";
  const diff = Math.round((Date.parse(iso) - now.getTime()) / 1000);
  if (Math.abs(diff) < 30) return "now";
  return diff > 0 ? `in ${duration(diff)}` : `${duration(-diff)} ago`;
}

export const STATUS_LABEL: Record<JobStatusName, string> = {
  RUNNING: "Running",
  STALE: "Stale run",
  SUCCEEDED: "Succeeded",
  PARTIAL: "Partial",
  FAILED: "Failed",
  SKIPPED: "Paused",
  WAITING_ON_LOCK: "Waiting on lock",
  DISABLED: "Schedules off",
  NEVER_RAN: "Never ran",
};

/** Any run's status in words, also one this page does not know. */
export const statusWords = (status: string) =>
  status in STATUS_LABEL
    ? STATUS_LABEL[status as JobStatusName]
    : status.charAt(0) + status.slice(1).toLowerCase().replaceAll("_", " ");

/** CSS tone class for a status word from any of the three job kinds. */
export function tone(status: string): string {
  switch (status) {
    case "SUCCEEDED":
    case "COMPLETED":
    case "DONE":
      return "jd-ok";
    case "RUNNING":
    case "QUEUED":
    case "PENDING":
      return "jd-run";
    case "PARTIAL":
    case "SKIPPED":
    case "WAITING_ON_LOCK":
    case "STALE":
    case "DONE_WITH_FAILURES":
    case "CANCELLED":
      return "jd-warn";
    case "FAILED":
      return "jd-bad";
    default:
      return "jd-off";
  }
}

export const INTERVAL_LABEL: Record<string, string> = {
  DAY: "Daily bars",
  MINUTE_1: "1-minute bars",
  MINUTE_5: "5-minute bars",
  MINUTE_15: "15-minute bars",
  HOUR_1: "Hourly bars",
};

export const fmt = (n: number): string => n.toLocaleString("en-IN");

/** Shortens long run details for a table cell; the full text stays in the title. */
export const clip = (s: string, max = 160): string => (s.length > max ? `${s.slice(0, max)}…` : s);
