import { describe, expect, it } from "vitest";
import type { BackfillStatus } from "@/api/schemas";
import { run } from "@/test/fixtures";
import { backfillItemsPerHour, backfillProgress } from "./backfill";

function req(p: Partial<BackfillStatus> & Pick<BackfillStatus, "id">): BackfillStatus {
  return {
    source: "FAKE",
    interval: "MINUTE_1",
    from: "2026-01-01",
    to: "2026-01-31",
    series: "EQ",
    status: "PENDING",
    pending: 0,
    done: 0,
    failed: 0,
    candlesStored: 0,
    firstFailures: [],
    ...p,
  };
}

describe("backfill progress", () => {
  it("sums a set of consecutive requests, skipping cancelled, older and finished sets", () => {
    const progress = backfillProgress([
      req({ id: 13, interval: "DAY", status: "DONE", done: 3 }),
      req({ id: 12, from: "2025-11-01", to: "2025-11-30", pending: 2, failed: 1, firstFailures: ["X: bad"] }),
      req({ id: 11, from: "2025-12-01", to: "2025-12-31", status: "CANCELLED", pending: 3 }),
      req({ id: 10, from: "2026-01-01", to: "2026-01-31", pending: 3 }),
      req({ id: 9, from: "2026-02-01", to: "2026-02-02", status: "DONE", done: 3, candlesStored: 30 }),
      req({ id: 8, interval: "DAY", status: "DONE", done: 5 }),
      req({ id: 7, status: "DONE", done: 9, firstFailures: ["OLD: stale"] }),
    ]);

    expect(progress).toHaveLength(1);
    expect(progress[0]).toMatchObject({
      interval: "MINUTE_1",
      requests: 3,
      requestsFinished: 1,
      done: 3,
      failed: 1,
      pending: 5,
      candlesStored: 30,
      from: "2025-11-01",
      to: "2026-02-02",
      firstFailures: ["X: bad"],
    });
    expect(progress[0]?.current?.id).toBe(10);
  });

  it("lists intraday intervals before DAY", () => {
    const progress = backfillProgress([
      req({ id: 2, interval: "DAY", pending: 1 }),
      req({ id: 1, interval: "MINUTE_1", pending: 1 }),
    ]);
    expect(progress.map((p) => p.interval)).toEqual(["MINUTE_1", "DAY"]);
  });

  it("measures items an hour over the span of backfill runs finished in the window", () => {
    const now = new Date("2026-11-26T12:00:00Z");
    const runs = [
      run({
        id: 1,
        jobName: "backfill",
        itemsOk: 790,
        itemsFailed: 10,
        startedAt: "2026-11-26T11:30:00Z",
        finishedAt: "2026-11-26T11:45:00Z",
      }),
      run({
        id: 2,
        jobName: "backfill",
        itemsOk: 800,
        startedAt: "2026-11-26T11:15:00Z",
        finishedAt: "2026-11-26T11:30:00Z",
      }),
      run({ id: 3, jobName: "backfill", itemsOk: 800, finishedAt: "2026-11-26T09:00:00Z" }),
      run({ id: 4, jobName: "eod-candles", itemsOk: 2800, finishedAt: "2026-11-26T11:50:00Z" }),
      run({ id: 5, jobName: "backfill", status: "RUNNING", finishedAt: null }),
    ];
    expect(backfillItemsPerHour(runs, now)).toBe(3200);
    expect(backfillItemsPerHour([], now)).toBeNull();
  });
});
