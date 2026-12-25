import { fireEvent, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it, vi } from "vitest";
import type { JobsDashboard, ScheduledJobView } from "@/api/schemas";
import { addDays, istDate } from "@/lib/time";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";
import { delay, duration } from "./jobs-format";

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

describe("Jobs", () => {
  it("sums up, lists one row per job and shows details on demand", async () => {
    backend();
    renderApp("/v2/operations?area=jobs");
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

    const executions = screen.getByRole("table", { name: "Execution jobs" });
    expect(within(executions).getByText("2 of 5: Replay signals")).toBeInTheDocument();
  });

  it("asks for a look only at jobs with a problem now, not at one a later run made good", async () => {
    const run = (id: number, status: "SUCCEEDED" | "PARTIAL" | "FAILED" | "RUNNING") => ({
      id,
      trigger: "SCHEDULE",
      windowFrom: "2026-12-02",
      windowTo: "2026-12-02",
      status,
      itemsOk: 1,
      itemsFailed: status === "PARTIAL" ? 1 : 0,
      detail: null,
      startedAt: "2026-12-02T14:00:00Z",
      finishedAt: status === "RUNNING" ? null : "2026-12-02T14:01:00Z",
      seconds: 60,
    });
    backend({
      ...DASHBOARD,
      jobs: [
        job({ name: "recovered", history: [run(3, "SUCCEEDED"), run(2, "PARTIAL"), run(1, "FAILED")] }),
        job({ name: "still-partial", status: "PARTIAL", history: [run(2, "PARTIAL"), run(1, "SUCCEEDED")] }),
        job({ name: "trying-again", status: "RUNNING", history: [run(2, "RUNNING"), run(1, "FAILED")] }),
      ],
    });
    renderApp("/v2/operations?area=jobs");
    const summary = await screen.findByRole("group", { name: "Jobs summary" });
    expect(within(summary).getByText("still-partial, trying-again")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Needs a look (2)" })).toBeInTheDocument();
  });

  it("runs a job now and cancels an execution job", async () => {
    const posts = backend();
    renderApp("/v2/operations?area=jobs");
    const user = userEvent.setup();
    vi.spyOn(window, "confirm").mockReturnValue(true);

    const eod = await screen.findByRole("row", { name: "Job eod-candles" });
    await user.click(within(eod).getByRole("button", { name: "Run now" }));
    await waitFor(() => {
      expect(posts).toContain("run eod-candles");
    });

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
    renderApp("/v2/operations?area=jobs");

    expect(await screen.findByText(/Schedules are off on this server/)).toBeInTheDocument();
    expect(screen.getByText("schedules are off in this process")).toBeInTheDocument();
    // With job execution off, Run now is unavailable: the backend refuses it with 409.
    const eod = screen.getByRole("row", { name: "Job eod-candles" });
    expect(within(eod).getByRole("button", { name: "Run now" })).toBeDisabled();
    expect(screen.getByText(/No execution job yet/)).toBeInTheDocument();
  });

  it("shows where an open request stands beside the queue's progress", async () => {
    const posts = backend();
    const request = {
      id: 12,
      source: "FAKE",
      interval: "MINUTE_1",
      from: "2026-11-01",
      to: "2026-11-30",
      status: "PENDING",
      pending: 600,
      done: 390,
      failed: 4,
      candlesStored: 99000,
      firstFailures: [
        "SHARE1: missing requested daily history | instrument=SHARE1 raw=0",
        "SHARE2: missing requested daily history | instrument=SHARE2 raw=0",
        "SHARE3: UPSTOX: HTTP 400 for NSE_EQ|X",
      ],
    };
    server.use(
      http.get("*/api/v1/owner/market-data/backfills", () => HttpResponse.json([request])),
      http.post("*/api/v1/owner/market-data/backfills/12/:action", ({ params }) => {
        posts.push(String(params.action));
        return HttpResponse.json({});
      }),
    );
    renderApp("/v2/operations?area=data&panel=fill");
    const user = userEvent.setup();
    expect(await screen.findByText(/Number 1 in the queue · finish about/)).toBeInTheDocument();
    expect(await screen.findByRole("progressbar", { name: "Backfill queue" })).toBeInTheDocument();
    expect(screen.getByText("No price was available for the day: SHARE1, SHARE2")).toBeInTheDocument();
    expect(screen.getByText("The provider refused the request: SHARE3")).toBeInTheDocument();
    expect(screen.getByText("and 1 more")).toBeInTheDocument();
    const ask = vi.spyOn(window, "confirm").mockReturnValue(false);
    await user.click(screen.getByRole("button", { name: "Cancel backfill 12" }));
    expect(posts).toEqual([]);
    ask.mockReturnValue(true);
    await user.click(screen.getByRole("button", { name: "Cancel backfill 12" }));
    await waitFor(() => {
      expect(posts).toEqual(["cancel"]);
    });
  });

  it("formats durations", () => {
    expect(duration(45)).toBe("45 s");
    expect(duration(250)).toBe("4 min 10 s");
    expect(duration(7500)).toBe("2 h 05 min");
    expect(duration(null)).toBe("—");
    expect(delay(3.7)).toBe("under 1 s");
    expect(delay(5093.9)).toBe("5.1 s");
    expect(delay(890122.8)).toBe("14 min 50 s");
    expect(delay(null)).toBe("—");
  });
});

describe("Job switches", () => {
  const hold = (over: object) => ({
    name: "eod-candles",
    revision: 1,
    active: true,
    untilTurnedOn: true,
    until: null,
    actor: "owner",
    reason: "Not needed",
    ...over,
  });

  it("turns a job off until it is turned on again, and on with the shown revision", async () => {
    backend();
    const user = userEvent.setup();
    let current: object[] = [];
    const sent: unknown[] = [];
    server.use(
      http.get("*/api/v1/jobs/maintenance", () => HttpResponse.json(current)),
      http.post("*/api/v1/jobs/maintenance/eod-candles", async ({ request }) => {
        const change = (await request.json()) as { minutes: number };
        sent.push(change);
        const next = hold(change.minutes === 0 ? { active: false, untilTurnedOn: false, revision: 2 } : {});
        current = [next];
        return HttpResponse.json(next);
      }),
    );
    renderApp("/v2/operations?area=jobs");
    const row = await screen.findByRole("row", { name: "Job eod-candles" });
    const control = within(row).getByRole("switch", { name: "eod-candles" });
    await waitFor(() => {
      expect(control).toBeEnabled();
    });
    expect(control).toBeChecked();

    await user.click(control);
    expect(sent).toEqual([]);
    expect(screen.getByLabelText("For how long")).toHaveDisplayValue("Until I turn it on again");
    await user.type(screen.getByLabelText(/^Why/), "Not needed");
    await user.click(screen.getByRole("button", { name: "Turn off" }));
    expect(await within(row).findByText("turned off")).toBeInTheDocument();
    expect(within(row).getByText("not until turned on")).toBeInTheDocument();
    expect(within(row).getByRole("button", { name: "Run now" })).toBeEnabled();
    expect(control).not.toBeChecked();
    await user.click(screen.getByRole("button", { name: "Turned off or paused (1)" }));
    expect(screen.queryByRole("row", { name: "Job backfill" })).not.toBeInTheDocument();

    await user.click(screen.getByRole("switch", { name: "eod-candles" }));
    expect(screen.queryByLabelText("For how long")).not.toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Turn on" }));
    expect(await screen.findByText("No job is off.")).toBeInTheDocument();
    expect(sent).toEqual([
      { minutes: -1, reason: "Not needed", revision: 0 },
      { minutes: 0, reason: "Turned on in Operations Center", revision: 1 },
    ]);
  });

  it("pauses for a while, and never shows a switch it could not read as on", async () => {
    backend();
    server.use(
      http.get("*/api/v1/jobs/maintenance", () =>
        HttpResponse.json([hold({ untilTurnedOn: false, until: "2099-01-01T01:00:00Z" })]),
      ),
    );
    const first = renderApp("/v2/operations?area=jobs");
    expect(await screen.findByText(/^paused until/)).toBeInTheDocument();
    first.unmount();

    server.use(http.get("*/api/v1/jobs/maintenance", () => new HttpResponse(null, { status: 500 })));
    renderApp("/v2/operations?area=jobs");
    expect(await screen.findByText(/The switches could not be read/)).toBeInTheDocument();
    expect(screen.getByRole("switch", { name: "eod-candles" })).toBeDisabled();
  });
});

describe("NSE and BSE news among the data sources", () => {
  it("shows the job that collects them, with its switch, instead of four switches that say off", async () => {
    const exchange = job({ name: "exchange-rss-poll", purpose: "Collect NSE and BSE news" });
    backend({ ...DASHBOARD, jobs: [exchange] });
    const feed = (id: string, name: string) => ({
      id,
      name,
      type: "EXCHANGE_RSS",
      region: "India",
      readiness: "NOT_ALLOWLISTED",
      health: "DISABLED",
      controllable: false,
      enabled: false,
      intervalMinutes: 30,
      lastAttempt: null,
      lastSuccess: null,
      retryAt: null,
      lastEventSeen: null,
      latestAvailableAt: null,
      observedCount: null,
      newCount: null,
      storedCount: 0,
      quarantinedCount: 0,
      sourceReference: "https://example.test/feed",
    });
    server.use(
      http.get("*/api/v1/operations/intelligence/feeds", () =>
        HttpResponse.json([
          feed("NSE_ANNOUNCEMENTS", "NSE Corporate Announcements"),
          feed("BSE_ANNOUNCEMENTS", "BSE Corporate Announcements"),
          feed("OTHER", "Another source"),
        ]),
      ),
      http.get("*/api/v1/jobs/maintenance", () => HttpResponse.json([])),
    );
    renderApp("/v2/operations?area=data");
    const row = await screen.findByRole("row", { name: "Source NSE and BSE announcements" });
    expect(within(row).getByText("ok")).toBeInTheDocument();
    await waitFor(() => {
      expect(within(row).getByRole("switch")).toBeEnabled();
    });
    expect(within(row).getByRole("switch")).toBeChecked();
    expect(screen.queryByRole("row", { name: "Source NSE Corporate Announcements" })).not.toBeInTheDocument();
    expect(screen.getByRole("row", { name: "Source Another source" })).toBeInTheDocument();
    await userEvent.setup().click(within(row).getByRole("button", { name: /^Details of/ }));
    expect(screen.getByText("NSE Corporate Announcements, BSE Corporate Announcements")).toBeInTheDocument();
  });
});

describe("Job history", () => {
  const today = istDate(new Date());
  const yesterday = addDays(today, -1);
  const run = (id: number, status: "SUCCEEDED" | "PARTIAL" | "FAILED", detail: string) => ({
    id,
    trigger: "SCHEDULE",
    windowFrom: yesterday,
    windowTo: yesterday,
    status,
    itemsOk: 5,
    itemsFailed: 0,
    detail,
    startedAt: `${yesterday}T14:00:00Z`,
    finishedAt: `${yesterday}T14:01:00Z`,
    seconds: 60,
  });

  function history() {
    backend();
    const asked: URL[] = [];
    const reruns: unknown[] = [];
    server.use(
      http.get("*/api/v1/jobs/:name/history", ({ request, params }) => {
        const url = new URL(request.url);
        asked.push(url);
        const job = String(params.name);
        const outcome = url.searchParams.get("outcome");
        const runs = [run(2, "FAILED", "provider refused"), run(1, "SUCCEEDED", "all stored")];
        const matching = runs.filter((r) => !outcome || r.status === outcome);
        return HttpResponse.json({
          history: {
            job,
            from: url.searchParams.get("from"),
            to: url.searchParams.get("to"),
            summary: {
              runs: 2,
              succeeded: 1,
              partial: 0,
              failed: 1,
              running: 0,
              itemsOk: 10,
              itemsFailed: 0,
              typicalSeconds: 60,
              longestSeconds: 60,
            },
            days: [{ day: yesterday, succeeded: 1, partial: 0, failed: 1, running: 0 }],
            matching: matching.length,
            runs: matching,
          },
          actions: [],
          rerun:
            job === "paper-trading"
              ? { possible: false, maxDays: 0, note: "Not possible for past dates." }
              : { possible: true, maxDays: 31, note: "Loads them again." },
        });
      }),
      http.post("*/api/v1/jobs/:name/rerun", async ({ request }) => {
        reruns.push(await request.json());
        return reruns.length === 1
          ? HttpResponse.json({ message: "Queued 7 shares." }, { status: 202 })
          : HttpResponse.json({ status: 409, detail: "Still waiting." }, { status: 409 });
      }),
    );
    return { asked, reruns };
  }

  async function open(user: ReturnType<typeof userEvent.setup>, job: string) {
    renderApp("/v2/operations?area=jobs");
    await user.selectOptions(await screen.findByLabelText("Job"), job);
    return screen.findByRole("table", { name: `Runs of ${job}` });
  }

  it("shows the chosen job for the chosen period and outcome", async () => {
    const { asked } = history();
    const user = userEvent.setup();
    const table = await open(user, "eod-candles");
    expect(within(table).getByText("provider refused")).toBeInTheDocument();
    expect(asked.at(-1)?.searchParams.get("from")).toBe(addDays(today, -6));
    expect(asked.at(-1)?.searchParams.get("to")).toBe(today);

    await user.click(screen.getByRole("button", { name: "30 days" }));
    await waitFor(() => {
      expect(asked.at(-1)?.searchParams.get("from")).toBe(addDays(today, -29));
    });
    await user.selectOptions(screen.getByLabelText("Outcome"), "SUCCEEDED");
    await waitFor(() => {
      expect(screen.queryByText("provider refused")).not.toBeInTheDocument();
    });
    expect(screen.getByText("all stored")).toBeInTheDocument();
  });

  it("runs a job again for past dates only after a second click, and says why it could not", async () => {
    const { reruns } = history();
    const user = userEvent.setup();
    await open(user, "eod-candles");
    await user.click(screen.getByRole("button", { name: /^Run again for/ }));
    expect(reruns).toEqual([]);
    await user.click(screen.getByRole("button", { name: "Yes, run it again" }));
    expect(await screen.findByText("Queued 7 shares.")).toBeInTheDocument();
    // Today is left to the ordinary run.
    expect(reruns).toEqual([{ from: addDays(today, -6), to: yesterday }]);

    await user.click(screen.getByRole("button", { name: /^Run again for/ }));
    await user.click(screen.getByRole("button", { name: "Yes, run it again" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("Not started: Still waiting.");
  });

  it("offers run again beside each job, with its own dates", async () => {
    const { reruns } = history();
    const user = userEvent.setup();
    renderApp("/v2/operations?area=jobs");
    await user.click(await screen.findByRole("button", { name: "Run again eod-candles" }));
    const box = await screen.findByRole("region", { name: "Run eod-candles for past dates" });
    const day = addDays(today, -4);
    fireEvent.change(within(box).getByLabelText("First date"), { target: { value: day } });
    fireEvent.change(within(box).getByLabelText("Last date"), { target: { value: addDays(day, -1) } });
    expect(within(box).getByText("The last date is before the first.")).toBeInTheDocument();
    fireEvent.change(within(box).getByLabelText("Last date"), { target: { value: day } });
    await user.click(within(box).getByRole("button", { name: /^Run again for/ }));
    expect(reruns).toEqual([]);
    await user.click(within(box).getByRole("button", { name: "Yes, run it again" }));
    expect(await within(box).findByText("Queued 7 shares.")).toBeInTheDocument();
    expect(reruns).toEqual([{ from: day, to: day }]);

    await user.click(screen.getByRole("button", { name: "Run again paper-trading" }));
    const none = await screen.findByRole("region", { name: "Run paper-trading for past dates" });
    expect(within(none).getByText(/Not possible for past dates\./)).toBeInTheDocument();
    expect(within(none).queryByLabelText("First date")).not.toBeInTheDocument();
  });

  it("offers no re-run for a job that would know the future", async () => {
    history();
    await open(userEvent.setup(), "paper-trading");
    expect(screen.getByText(/Not possible for past dates\./)).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /^Run again for/ })).not.toBeInTheDocument();
  });
});
