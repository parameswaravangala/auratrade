import { screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it, vi } from "vitest";
import type { JobsDashboard, ScheduledJobView } from "@/api/schemas";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";
import { duration } from "./jobs-format";

// Synthetic values only (CLAUDE.md: fixtures are synthetic).
const notMeasurable = {
  measurable: false,
  percent: null,
  done: null,
  total: null,
  unit: null,
  perHour: null,
  estimatedFinish: null,
  basis: "This job does not count its progress.",
};

const job = (over: Partial<ScheduledJobView>): ScheduledJobView => ({
  name: "eod-candles",
  purpose: "Loads the day's daily bars.",
  schedule: {
    cron: "0 30 19 * * *",
    words: "daily at 19:30",
    otherTriggers: "and after startup",
    active: true,
    nextRun: "2026-12-04T14:00:00Z",
  },
  status: "SUCCEEDED",
  statusDetail: null,
  lock: null,
  owed: { due: false, from: null, to: null, note: null, error: null },
  coveredThrough: "2026-12-02",
  lastTrigger: null,
  running: null,
  lastRun: {
    id: 7,
    trigger: "SCHEDULE",
    windowFrom: "2026-12-02",
    windowTo: "2026-12-02",
    status: "SUCCEEDED",
    itemsOk: 2100,
    itemsFailed: 0,
    detail: "2100 shares",
    startedAt: "2026-12-02T14:00:00Z",
    finishedAt: "2026-12-02T14:04:10Z",
    seconds: 250,
  },
  progress: notMeasurable,
  typicalSeconds: 240,
  typicalSample: 5,
  durations: [
    { startedAt: "2026-12-01T14:00:00Z", seconds: 230, status: "SUCCEEDED" },
    { startedAt: "2026-12-02T14:00:00Z", seconds: 250, status: "SUCCEEDED" },
  ],
  history: [],
  ...over,
});

const DASHBOARD: JobsDashboard = {
  generatedAt: "2026-12-03T14:00:00Z",
  schedulesEnabled: true,
  jobs: [
    job({}),
    job({
      name: "backfill",
      purpose: "Works through open history backfill requests.",
      schedule: {
        cron: "0 */15 * * * *",
        words: "every 15 minutes",
        otherTriggers: null,
        active: true,
        nextRun: "2026-12-03T14:15:00Z",
      },
      status: "RUNNING",
      statusDetail: "Running (SCHEDULE trigger).",
      lock: { holder: "auratrade-x", thisProcess: true, leaseUntil: "2026-12-03T14:08:00Z", held: true },
      owed: { due: true, from: "2026-11-01", to: "2026-11-30", note: null, error: null },
      progress: {
        measurable: true,
        percent: 40,
        done: 400,
        total: 1000,
        unit: "items",
        perHour: 300,
        estimatedFinish: "2026-12-03T16:00:00Z",
        basis: "Estimate from items finished in the last 60 minutes, in work order.",
      },
    }),
    job({
      name: "paper-trading",
      status: "FAILED",
      statusDetail: "could not work out what is due: calendar does not cover 2027",
      owed: { due: false, from: null, to: null, note: null, error: "calendar does not cover 2027" },
      history: [
        {
          id: 3,
          trigger: "MANUAL",
          windowFrom: "2026-12-01",
          windowTo: "2026-12-01",
          status: "FAILED",
          itemsOk: 0,
          itemsFailed: 0,
          detail: "IllegalStateException: no EOD bars",
          startedAt: "2026-12-01T15:00:00Z",
          finishedAt: "2026-12-01T15:00:05Z",
          seconds: 5,
        },
      ],
    }),
  ],
  executions: [
    {
      id: "6f1c6f1e-0000-4000-8000-000000000001",
      type: "STRATEGY_VALIDATION",
      displayName: "Strategy validation · rs",
      status: "RUNNING",
      stageName: "Replay signals",
      stageNumber: 2,
      stageCount: 5,
      stageProgress: {
        measurable: true,
        percent: 25,
        done: 25,
        total: 100,
        unit: "of the current stage",
        perHour: null,
        estimatedFinish: "2026-12-03T14:05:00Z",
        basis: "Current stage only, at its pace so far.",
      },
      message: "replaying",
      error: null,
      createdAt: "2026-12-03T13:50:00Z",
      startedAt: "2026-12-03T13:50:00Z",
      finishedAt: null,
      seconds: 600,
      cancellable: true,
    },
  ],
  backfills: {
    overall: {
      measurable: true,
      percent: 40,
      done: 400,
      total: 1000,
      unit: "items",
      perHour: 300,
      estimatedFinish: "2026-12-03T16:00:00Z",
      basis: "Estimate from items finished in the last 60 minutes, in work order.",
    },
    itemsPerHour: 300,
    open: [
      {
        id: 12,
        source: "FAKE",
        interval: "MINUTE_1",
        from: "2026-11-01",
        to: "2026-11-30",
        series: "EQ",
        status: "PENDING",
        pending: 600,
        done: 390,
        failed: 10,
        candlesStored: 99000,
        percent: 40,
        finishedLastHour: 300,
        queuePosition: 1,
        estimatedFinish: "2026-12-03T16:00:00Z",
        lastError: "SHARE9: validation: OHLC_INCONSISTENT",
        createdAt: "2026-12-03T10:00:00Z",
        finishedAt: null,
      },
    ],
    recent: [],
  },
  notes: ["Skipped, lock-blocked and plan-failure triggers are remembered in memory by this process only."],
};

function backend(data: JobsDashboard = DASHBOARD) {
  const posts: string[] = [];
  server.use(
    http.get("*/api/v1/jobs/dashboard", () => HttpResponse.json(data)),
    http.post("*/api/v1/jobs/:name/run", ({ params }) => {
      posts.push(`run ${String(params.name)}`);
      return HttpResponse.json({ job: params.name, result: "STARTED" }, { status: 202 });
    }),
    http.post("*/api/v1/jobs/backfills/:id/cancel", ({ params }) => {
      posts.push(`cancel backfill ${String(params.id)}`);
      return new HttpResponse(null, { status: 204 });
    }),
    http.post("*/api/v1/jobs/executions/:id/cancel", ({ params }) => {
      posts.push(`cancel execution ${String(params.id)}`);
      return HttpResponse.json({ id: params.id, requested: true });
    }),
  );
  return posts;
}

describe("Jobs dashboard on Data Health", () => {
  it("shows each job's schedule, status, progress and last run as the backend computed them", async () => {
    backend();
    renderApp("/v2/dashboard");

    const eod = await screen.findByRole("article", { name: "Job eod-candles" });
    expect(within(eod).getByText("Succeeded")).toBeInTheDocument();
    expect(within(eod).getByText(/daily at 19:30 IST, and after startup/)).toBeInTheDocument();
    expect(
      within(eod).getByText(/Not measurable\. This job does not count its progress\./),
    ).toBeInTheDocument();
    expect(
      within(eod).getByText(/Usually takes 4 min \(median of the last 5 completed runs\)/),
    ).toBeInTheDocument();
    expect(within(eod).getByText(/2,100 ok/)).toBeInTheDocument();
    expect(
      within(eod).getByRole("img", { name: "Durations of the last 2 runs of eod-candles" }),
    ).toBeInTheDocument();

    const backfill = screen.getByRole("article", { name: "Job backfill" });
    expect(within(backfill).getByText("Running")).toBeInTheDocument();
    expect(within(backfill).getByRole("progressbar", { name: "Progress of backfill" })).toHaveAttribute(
      "aria-valuenow",
      "40",
    );
    expect(within(backfill).getByText(/held by this process/)).toBeInTheDocument();
    expect(within(backfill).getByText("2026-11-01 to 2026-11-30")).toBeInTheDocument();
    expect(within(backfill).getByRole("button", { name: "Run now" })).toBeDisabled();

    const paper = screen.getByRole("article", { name: "Job paper-trading" });
    expect(within(paper).getByText("cannot plan: calendar does not cover 2027")).toBeInTheDocument();
    expect(within(paper).getByText(/IllegalStateException: no EOD bars/)).toBeInTheDocument();

    const executions = screen.getByRole("table", { name: "Execution jobs" });
    expect(within(executions).getByText("2 of 5: Replay signals")).toBeInTheDocument();

    const open = screen.getByRole("table", { name: "Open backfills" });
    expect(within(open).getByText(/390 done, 10 failed, 600 pending/)).toBeInTheDocument();
    expect(within(open).getByText("SHARE9: validation: OHLC_INCONSISTENT")).toBeInTheDocument();
    expect(screen.getByText("SCHEDULES ON")).toBeInTheDocument();
  });

  it("runs a job now, cancels a backfill and an execution job, and opens the history", async () => {
    const posts = backend();
    renderApp("/v2/dashboard");
    const user = userEvent.setup();
    vi.spyOn(window, "confirm").mockReturnValue(true);

    const eod = await screen.findByRole("article", { name: "Job eod-candles" });
    await user.click(within(eod).getByRole("button", { name: "Run now" }));
    await waitFor(() => {
      expect(posts).toContain("run eod-candles");
    });

    const paper = screen.getByRole("article", { name: "Job paper-trading" });
    await user.click(within(paper).getByRole("button", { name: "History (1)" }));
    expect(within(paper).getByRole("table", { name: "Run history of paper-trading" })).toBeInTheDocument();

    const open = screen.getByRole("table", { name: "Open backfills" });
    await user.click(within(open).getByRole("button", { name: "Cancel" }));
    await waitFor(() => {
      expect(posts).toContain("cancel backfill 12");
    });

    const executions = screen.getByRole("table", { name: "Execution jobs" });
    await user.click(within(executions).getByRole("button", { name: "Cancel" }));
    await waitFor(() => {
      expect(posts).toContain("cancel execution 6f1c6f1e-0000-4000-8000-000000000001");
    });
  });

  it("says when schedules are off and when there is no open backfill", async () => {
    backend({
      ...DASHBOARD,
      schedulesEnabled: false,
      jobs: [job({ status: "DISABLED", schedule: { ...job({}).schedule, active: false, nextRun: null } })],
      executions: [],
      backfills: {
        overall: {
          ...DASHBOARD.backfills.overall,
          ...{ measurable: false, percent: null, basis: "No open backfill request." },
        },
        itemsPerHour: 0,
        open: [],
        recent: [],
      },
    });
    renderApp("/v2/dashboard");

    expect(await screen.findByText("SCHEDULES OFF")).toBeInTheDocument();
    expect(screen.getByText("schedules off in this process")).toBeInTheDocument();
    expect(screen.getByText(/Not measurable\. No open backfill request\./)).toBeInTheDocument();
    expect(screen.getByText(/No execution job yet/)).toBeInTheDocument();
  });

  it("formats durations", () => {
    expect(duration(45)).toBe("45 s");
    expect(duration(250)).toBe("4 min 10 s");
    expect(duration(7500)).toBe("2 h 05 min");
    expect(duration(null)).toBe("—");
  });
});
