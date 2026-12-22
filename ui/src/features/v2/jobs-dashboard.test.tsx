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
    http.get("*/api/v1/jobs/maintenance", () => HttpResponse.json([])),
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
  it("sums up, lists one row per job and shows details on demand", async () => {
    backend();
    renderApp("/v2/dashboard");
    const user = userEvent.setup();

    const summary = await screen.findByRole("group", { name: "Jobs summary" });
    expect(within(summary).getByText("backfill, 1 long run")).toBeInTheDocument();
    expect(within(summary).getByText("paper-trading")).toBeInTheDocument();

    const rows = within(screen.getByRole("table", { name: "Scheduled jobs" })).getAllByRole("row");
    expect(rows.map((r) => r.getAttribute("aria-label")).filter(Boolean)).toEqual([
      "Job backfill",
      "Job paper-trading",
      "Job eod-candles",
    ]); // running first, then problems

    const eod = screen.getByRole("row", { name: "Job eod-candles" });
    expect(within(eod).getByText("daily at 19:30")).toBeInTheDocument();
    const backfill = screen.getByRole("row", { name: "Job backfill" });
    expect(within(backfill).getByRole("progressbar", { name: "Progress of backfill" })).toHaveAttribute(
      "aria-valuenow",
      "40",
    );
    expect(within(backfill).getByRole("button", { name: "Run now" })).toBeDisabled();

    await user.click(within(eod).getByRole("button", { name: "Show details of eod-candles" }));
    const details = screen.getByRole("region", { name: "Details of eod-candles" });
    expect(within(details).getByText(/daily at 19:30 IST, and after startup/)).toBeInTheDocument();
    expect(
      within(details).getByText(/Not measurable\. This job does not count its progress\./),
    ).toBeInTheDocument();
    expect(within(details).getByText(/Usually takes 4 min \(median of the last 5/)).toBeInTheDocument();
    expect(within(details).getByText(/2,100 ok/)).toBeInTheDocument();
    expect(
      within(details).getByRole("img", { name: "Durations of the last 2 runs of eod-candles" }),
    ).toBeInTheDocument();

    const paper = screen.getByRole("row", { name: "Job paper-trading" });
    await user.click(within(paper).getByRole("button", { name: "Show details of paper-trading" }));
    const pd = screen.getByRole("region", { name: "Details of paper-trading" });
    expect(within(pd).getByText("cannot plan: calendar does not cover 2027")).toBeInTheDocument();
    expect(within(pd).getByRole("table", { name: "Run history of paper-trading" })).toBeInTheDocument();
    expect(screen.queryByRole("region", { name: "Details of eod-candles" })).not.toBeInTheDocument();

    await user.click(screen.getByRole("tab", { name: /History backfill/ }));
    const open = screen.getByRole("table", { name: "Open backfills" });
    expect(within(open).getByText(/390 done, 10 failed, 600 pending/)).toBeInTheDocument();
    expect(within(open).getByText("SHARE9: validation: OHLC_INCONSISTENT")).toBeInTheDocument();

    await user.click(screen.getByRole("tab", { name: /Long runs/ }));
    const executions = screen.getByRole("table", { name: "Execution jobs" });
    expect(within(executions).getByText("2 of 5: Replay signals")).toBeInTheDocument();
    expect(screen.getByText("SCHEDULES ON")).toBeInTheDocument();
  });

  it("runs a job now and cancels a backfill and an execution job", async () => {
    const posts = backend();
    renderApp("/v2/dashboard");
    const user = userEvent.setup();
    vi.spyOn(window, "confirm").mockReturnValue(true);

    const eod = await screen.findByRole("row", { name: "Job eod-candles" });
    await user.click(within(eod).getByRole("button", { name: "Run now" }));
    await waitFor(() => {
      expect(posts).toContain("run eod-candles");
    });

    await user.click(screen.getByRole("tab", { name: /History backfill/ }));
    await user.click(
      within(screen.getByRole("table", { name: "Open backfills" })).getByRole("button", { name: "Cancel" }),
    );
    await waitFor(() => {
      expect(posts).toContain("cancel backfill 12");
    });

    await user.click(screen.getByRole("tab", { name: /Long runs/ }));
    await user.click(
      within(screen.getByRole("table", { name: "Execution jobs" })).getByRole("button", { name: "Cancel" }),
    );
    await waitFor(() => {
      expect(posts).toContain("cancel execution 6f1c6f1e-0000-4000-8000-000000000001");
    });
  });

  it("says when schedules are off and when there is nothing open", async () => {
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
    const user = userEvent.setup();

    expect(await screen.findByText("SCHEDULES OFF")).toBeInTheDocument();
    expect(screen.getByText("schedules are off in this process")).toBeInTheDocument();
    expect(screen.getByText("no open request")).toBeInTheDocument();
    // With job execution off, Run now is unavailable: the backend refuses it with 409.
    const eod = screen.getByRole("row", { name: "Job eod-candles" });
    expect(within(eod).getByRole("button", { name: "Run now" })).toBeDisabled();
    await user.click(screen.getByRole("tab", { name: /History backfill/ }));
    expect(screen.getByText(/Not measurable\. No open backfill request\./)).toBeInTheDocument();
    await user.click(screen.getByRole("tab", { name: /Long runs/ }));
    expect(screen.getByText(/No execution job yet/)).toBeInTheDocument();
  });

  it("formats durations", () => {
    expect(duration(45)).toBe("45 s");
    expect(duration(250)).toBe("4 min 10 s");
    expect(duration(7500)).toBe("2 h 05 min");
    expect(duration(null)).toBe("—");
  });
});

it("requires a reason, sends the displayed revision and displays an active hold", async () => {
  backend();
  const user = userEvent.setup();
  let saved = false;
  const row = {
    name: "eod-candles",
    revision: 1,
    active: true,
    until: "2027-01-01T01:00:00Z",
    actor: "owner",
    reason: "Vendor outage",
  };
  server.use(
    http.get("*/api/v1/jobs/maintenance", () => HttpResponse.json(saved ? [row] : [])),
    http.post("*/api/v1/jobs/maintenance/eod-candles", async ({ request }) => {
      expect(await request.json()).toEqual({ minutes: 15, reason: "Vendor outage", revision: 0 });
      saved = true;
      return HttpResponse.json(row);
    }),
  );
  renderApp("/v2/dashboard");
  await user.click(await screen.findByRole("button", { name: "Schedule holds (0)" }));
  const controls = within(screen.getByRole("region", { name: "Operator controls" }));
  const pause = controls.getAllByRole("button", { name: "Pause schedule" })[0];
  if (!pause) throw new Error("No schedule");
  await user.click(pause);
  expect(controls.getByText("Confirm pause")).toBeDisabled();
  await user.type(controls.getByLabelText("Reason for audit"), "Vendor outage");
  await user.click(controls.getByText("Confirm pause"));
  expect(await controls.findByText(/Saved revision 1/)).toBeInTheDocument();
  expect(controls.getByText("Schedule holds (1)")).toBeInTheDocument();
});
