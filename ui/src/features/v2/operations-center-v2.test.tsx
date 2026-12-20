import { fireEvent, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import type { OperationsOverview } from "@/api/schemas";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";

// Synthetic values only (CLAUDE.md: fixtures are synthetic).
const step = (job: string, over: Partial<OperationsOverview["pipeline"][number]> = {}) => ({
  job,
  purpose: `${job} purpose`,
  level: "OK" as const,
  status: "SUCCEEDED",
  schedule: "daily at 20:00",
  nextRun: "2026-12-04T14:30:00Z",
  lastStartedAt: "2026-12-03T14:30:00Z",
  lastSeconds: 8,
  lastItemsOk: 120,
  lastItemsFailed: 0,
  lastDetail: null,
  coveredThrough: "2026-12-03",
  ranToday: true,
  ...over,
});

const OVERVIEW: OperationsOverview = {
  generatedAt: "2026-12-03T17:30:00Z",
  day: "2026-12-03",
  status: "FAILING",
  headline: "1 failing, 1 to look at",
  checksOk: 4,
  checksTotal: 6,
  checks: [
    { name: "eod-candles", level: "FAIL", detail: "last run FAILED" },
    { name: "Trading calendar", level: "WARN", detail: "does not cover 2027 yet" },
    { name: "Database", level: "OK", detail: "reachable · 2 ms" },
  ],
  counts: { runningNow: 1, runsToday: 7, completedToday: 6, failedToday: 1, executionsToday: 2 },
  pipeline: [
    step("instrument-master"),
    step("eod-candles", { level: "FAIL", status: "FAILED", lastDetail: "benchmark SAMPLE has no candle" }),
    step("paper-trading", { ranToday: false }),
  ],
  active: [
    {
      kind: "SCHEDULED",
      name: "backfill",
      detail: "Works through open backfill requests.",
      level: "OK",
      status: "RUNNING",
      progress: {
        measurable: true,
        percent: 40,
        done: 400,
        total: 1000,
        unit: "items",
        perHour: 300,
        estimatedFinish: "2026-12-03T19:30:00Z",
        basis: null,
      },
      startedAt: "2026-12-03T17:15:00Z",
      seconds: 900,
    },
  ],
  alerts: [
    {
      level: "FAIL",
      title: "eod-candles failed",
      detail: "benchmark SAMPLE has no candle",
      source: "eod-candles",
      at: "2026-12-03T14:00:05Z",
    },
    {
      level: "WARN",
      title: "Trading calendar",
      detail: "does not cover 2027 yet",
      source: "calendar",
      at: null,
    },
  ],
  timeline: [
    { at: "2026-12-03T14:00:05Z", level: "FAIL", source: "eod-candles", text: "eod-candles failed in 5 s" },
  ],
  services: [{ name: "PostgreSQL", level: "OK", state: "reachable · 2 ms", detail: null }],
  resources: [
    {
      name: "JVM heap used",
      unit: "MB",
      value: 512,
      max: 4096,
      series: [400, 450, 512],
      sampleSeconds: 30,
      source: "Micrometer",
    },
  ],
  notes: ["The status counts named checks; it is not a score."],
};

function backend(data: OperationsOverview = OVERVIEW) {
  const posts: string[] = [];
  server.use(
    http.get("*/api/v1/operations/overview", () => HttpResponse.json(data)),
    http.post("*/api/v1/jobs/:name/run", ({ params }) => {
      posts.push(String(params.name));
      return HttpResponse.json({ job: params.name, result: "STARTED" }, { status: 202 });
    }),
  );
  return posts;
}

describe("Operations Center", () => {
  it("loads historical coverage only on request and keeps unknown denominators explicit", async () => {
    backend();
    let requests = 0;
    server.use(
      http.get("*/api/v1/operations/historical-coverage", () => {
        requests++;
        return HttpResponse.json({
          generatedAt: "2026-12-03T17:30:00Z",
          source: "UPSTOX",
          basis: "Synthetic observation fixture",
          years: [
            {
              year: 2014,
              expectedSessions: null,
              observedSessions: 0,
              missingSessions: 0,
              unexpectedDates: 0,
              candleRows: 0,
              confirmedRows: 0,
              instruments: 0,
              status: "CALENDAR_UNVERIFIED",
            },
            {
              year: 2018,
              expectedSessions: 200,
              observedSessions: 150,
              missingSessions: 50,
              unexpectedDates: 1,
              candleRows: 500,
              confirmedRows: 300,
              instruments: 10,
              status: "HISTORICAL_ELIGIBILITY_UNVERIFIED",
            },
          ],
        });
      }),
    );
    renderApp("/v2/operations");
    const panel = await screen.findByRole("region", { name: "Historical daily candle coverage" });
    expect(requests).toBe(0);
    await userEvent.click(within(panel).getByRole("button", { name: "Load coverage" }));
    expect(await within(panel).findByText("75.00%")).toBeVisible();
    expect(
      within(panel).getByText("Historical eligibility and research certification remain unverified."),
    ).toBeVisible();
    expect(within(panel).getAllByText("Unverified")).toHaveLength(2);
    expect(requests).toBe(1);
    await userEvent.click(within(panel).getByRole("button", { name: "Refresh coverage" }));
    await waitFor(() => {
      expect(requests).toBe(2);
    });
  });

  it("shows verified coverage and flags the missing next year without guessing sessions", async () => {
    backend({
      ...OVERVIEW,
      alerts: [
        ...OVERVIEW.alerts,
        {
          level: "FAIL",
          title: "regime-snapshot failed",
          detail: "CalendarNotCoveredException: No trading calendar loaded for 2017",
          source: "regime-snapshot",
          at: null,
        },
      ],
    });
    server.use(
      http.get("*/api/v1/calendar/coverage", () =>
        HttpResponse.json({
          exchange: "NSE",
          timezone: "Asia/Kolkata",
          coveredYears: [2018, 2019, 2020, 2021, 2022, 2023, 2024, 2025, 2026],
          firstDate: "2018-01-01",
          lastDate: "2026-12-31",
          today: "2026-12-03",
          todayCovered: true,
          todayIsTradingDay: true,
          lastClosedSession: "2026-12-02",
          nextSession: null,
          nextYearCovered: false,
          coverageWarning: "2027 calendar missing",
          years: [],
        }),
      ),
    );
    renderApp("/v2/operations");
    const panel = await screen.findByRole("region", { name: "Trading Calendar Health" });
    expect(await within(panel).findByText(/Load the verified NSE 2027 calendar/)).toBeVisible();
    expect(within(panel).getByText(/Missing historical years: 2014, 2015, 2016, 2017/)).toBeVisible();
    expect(within(panel).getByText("Unknown")).toBeVisible();
    expect(within(panel).getByText("regime-snapshot failed")).toBeVisible();
  });

  it("records a documented IST release on a revised source trace", async () => {
    backend();
    const path = "*/api/v1/operations/intelligence/availability";
    const traceId = "b2df5954-30e5-4748-ac79-b5f80276ad01";
    let saved = false;
    server.use(
      http.get(`${path}/pending`, () =>
        HttpResponse.json(
          saved
            ? []
            : [
                {
                  traceId,
                  title: "Synthetic release",
                  source: "Fixture publisher",
                  sourceUrl: "https://example.test/release",
                  reportedPublication: null,
                  firstSeen: "2026-12-07T06:32:00Z",
                  rawPublicationTime: "7 Dec 2026 12:00:00",
                },
              ],
        ),
      ),
      http.post(`${path}/${traceId}/verify`, async ({ request }) => {
        expect(await request.json()).toMatchObject({
          availableAt: "2026-12-07T12:00:00+05:30",
          evidenceUrl: "https://example.test/release",
          reason: "Publisher confirms public release time",
        });
        saved = true;
        return HttpResponse.json({ revisedTraceId: "fixture-revised", assessment: { stage: "PRELIMINARY" } });
      }),
    );
    renderApp("/v2/operations");
    const panel = await screen.findByRole("region", { name: "Source availability review" });
    const user = userEvent.setup();
    await user.click(await within(panel).findByText("Fixture publisher · Synthetic release"));
    fireEvent.change(within(panel).getByLabelText("Documented public release (IST)"), {
      target: { value: "2026-12-07T12:00" },
    });
    await user.type(
      within(panel).getByLabelText("How the source confirms this release time"),
      "Publisher confirms public release time",
    );
    await user.click(within(panel).getByRole("button", { name: "Record evidence and re-screen" }));
    expect(await within(panel).findByText(/Evidence recorded.*fixture-revised/)).toBeVisible();
  });
  it("shows linked instrument news with separate source and observation times", async () => {
    backend();
    server.use(
      http.get("*/api/v1/operations/intelligence/instrument-news", () =>
        HttpResponse.json({
          configured: true,
          observedAt: "2026-12-07T06:32:00Z",
          stories: [
            {
              headline: "Synthetic market headline",
              sourceUrl: "https://upstox.com/news/fixture/",
              publisherTime: "2026-12-07T06:30:00Z",
              instrumentKeys: ["NSE_EQ|INE000000001"],
            },
          ],
        }),
      ),
    );
    renderApp("/v2/operations");
    const panel = await screen.findByRole("region", { name: "Upstox instrument news" });
    const link = await within(panel).findByRole("link", { name: "Synthetic market headline" });
    expect(link).toHaveAttribute("href", "https://upstox.com/news/fixture/");
    expect(within(panel).getByText(/specialist validation pending.*observed/i)).toBeVisible();
    expect(within(panel).getByText(/upstox.*published/i)).toBeVisible();
  });
  it("loads a selected CPI month with its source and observation time", async () => {
    backend();
    server.use(
      http.get("*/api/v1/operations/intelligence/macro/india-cpi", ({ request }) => {
        expect(new URL(request.url).searchParams.get("period")).toBe("2026-10");
        return HttpResponse.json({
          period: "2026-10",
          index: 110.25,
          inflationPercent: 5.4,
          observedAt: "2026-12-01T12:00:00Z",
          attribution: "Synthetic CPI source",
          sourceUrl: "https://example.test/cpi",
        });
      }),
    );
    renderApp("/v2/operations");
    const panel = await screen.findByRole("region", { name: "India headline CPI" });
    fireEvent.change(within(panel).getByLabelText("Reference month"), { target: { value: "2026-10" } });
    await userEvent.click(within(panel).getByRole("button", { name: "Fetch CPI" }));
    expect(await within(panel).findByText("5.40%")).toBeVisible();
    expect(within(panel).getByRole("link", { name: "Synthetic CPI source" })).toBeVisible();
  });
  it("claims a specialist draft and records an operator decision", async () => {
    backend();
    const traceId = "b2df5954-30e5-4748-ac79-b5f80276ad01";
    const draftVersion = "b2df5954-30e5-4748-ac79-b5f80276ad02";
    const path = "*/api/v1/operations/intelligence/operator-reviews";
    let draft = {
      traceId,
      draftVersion,
      reviewer: null as string | null,
      decision: null as string | null,
      decisionReason: null as string | null,
      completedAt: null,
      decidedAt: null,
      canReturn: true,
      flag: "SEMANTIC_VALIDATION_REQUIRED",
      summary: "A synthetic release [E1].",
      source: "Fixture source",
      sourceUrl: "https://example.test/evidence",
      publishedAt: null,
      availableAt: null,
    };
    server.use(
      http.get(path, () => HttpResponse.json({ viewer: "operator", drafts: [draft] })),
      http.post(`${path}/${traceId}/claim`, () => {
        draft = { ...draft, reviewer: "operator" };
        return HttpResponse.json(draft);
      }),
      http.post(`${path}/${traceId}/decision`, async ({ request }) => {
        const body = (await request.json()) as { decision: string; reason: string };
        draft = { ...draft, decision: body.decision, decisionReason: body.reason };
        return HttpResponse.json(draft);
      }),
    );
    renderApp("/v2/operations");
    const user = userEvent.setup();
    await user.click(await screen.findByText(/Fixture source · Review required/));
    await user.click(screen.getByRole("button", { name: "Claim draft" }));
    await user.type(await screen.findByRole("textbox", { name: "Reason" }), "Evidence checked");
    await user.click(screen.getByRole("button", { name: "Record decision" }));
    expect(await screen.findByText("Evidence checked")).toBeVisible();
  });
  it("labels provisional previews and hides them again when strict mode is restored", async () => {
    backend();
    let mode = "STRICT";
    const path = "*/api/v1/operations/intelligence/publication";
    server.use(
      http.get(path, () => HttpResponse.json({ mode })),
      http.post(path, async ({ request }) => {
        const payload = (await request.json()) as { mode: string };
        mode = payload.mode;
        return HttpResponse.json({ mode });
      }),
      http.get(`${path}/previews`, () =>
        HttpResponse.json([
          {
            traceId: "b2df5954-30e5-4748-ac79-b5f80276ad01",
            source: "Fixture source",
            sourceUrl: "https://example.test/announcement",
            eventType: "MACRO_OR_POLICY",
            publishedAt: null,
            sourceAvailableAt: "2026-12-03T17:00:00Z",
          },
        ]),
      ),
    );
    renderApp("/v2/operations");
    const user = userEvent.setup();
    const control = await screen.findByRole("checkbox", { name: "Allow provisional event previews" });
    expect(control).not.toBeChecked();
    await user.click(control);
    expect(await screen.findByRole("link", { name: "Fixture source" })).toBeVisible();
    expect(screen.getByText("Provisional — specialist validation pending.")).toBeVisible();
    await waitFor(() => expect(control).toBeEnabled());
    await user.click(control);
    await waitFor(() =>
      expect(screen.queryByRole("link", { name: "Fixture source" })).not.toBeInTheDocument(),
    );
  });

  it("shows the separate specialist switch and persists its changes", async () => {
    backend();
    const path = "*/api/v1/operations/intelligence/specialist-validation";
    let enabled = false;
    const data = () => ({
      setting: {
        enabled,
        changedAt: enabled ? "2026-12-09T05:05:00Z" : null,
        changedBy: enabled ? "fixture-owner" : null,
      },
      available: true,
      workload: { queued: 2, inFlight: 1 },
    });
    server.use(
      http.get(path, () => HttpResponse.json(data())),
      http.post(path, async ({ request }) => {
        const setting = (await request.json()) as { enabled: boolean };
        enabled = setting.enabled;
        return HttpResponse.json(data());
      }),
    );
    renderApp("/v2/operations");
    const control = await screen.findByRole("switch", { name: "Automatic specialist validation" });
    expect(control).not.toBeChecked();
    expect(screen.getByText("2 queued · 1 in flight")).toBeVisible();
    await userEvent.setup().click(control);
    await waitFor(() => expect(control).toBeChecked());
    expect(screen.getByText(/Last changed.*fixture-owner/)).toBeVisible();
  });

  it("shows the status as a count of checks, the counts, the chain and the failing step's facts", async () => {
    backend();
    renderApp("/v2/operations");

    const status = await screen.findByRole("region", { name: "Platform status" });
    expect(within(status).getByRole("img", { name: "4 of 6 checks fine" })).toBeInTheDocument();
    expect(within(status).getByText("1 failing, 1 to look at")).toBeInTheDocument();
    expect(within(screen.getByRole("region", { name: "Today's counts" })).getByText("7")).toBeInTheDocument();

    const pipeline = screen.getByRole("region", { name: "Nightly pipeline" });
    const steps = within(pipeline)
      .getAllByRole("button", { pressed: false })
      .concat(within(pipeline).getAllByRole("button", { pressed: true }));
    expect(steps).toHaveLength(3);
    // The failing step is inspected first.
    const inspector = within(pipeline).getByRole("region", { name: "Inspector eod-candles" });
    expect(within(inspector).getByText("benchmark SAMPLE has no candle")).toBeInTheDocument();
    expect(within(pipeline).getByText("NOT TODAY")).toBeInTheDocument();

    expect(
      within(screen.getByRole("region", { name: "Active jobs" })).getByRole("progressbar", {
        name: "Progress of backfill",
      }),
    ).toHaveAttribute("aria-valuenow", "40");
    expect(screen.getByText("512 MB of 4,096 MB")).toBeInTheDocument();
    expect(screen.getByText("eod-candles failed in 5 s")).toBeInTheDocument();
  });

  it("filters alerts and runs the inspected job", async () => {
    const posts = backend();
    renderApp("/v2/operations");
    const user = userEvent.setup();

    const alerts = await screen.findByRole("region", { name: "Alerts" });
    await user.click(within(alerts).getByRole("button", { name: "WARN 1" }));
    const list = within(alerts).getByRole("list", { name: "Alerts list" });
    expect(within(list).getAllByRole("listitem")).toHaveLength(1);
    expect(within(list).getByText("Trading calendar")).toBeInTheDocument();

    const pipeline = screen.getByRole("region", { name: "Nightly pipeline" });
    await user.click(within(pipeline).getByRole("button", { name: "paper-trading: succeeded" }));
    await user.click(within(pipeline).getByRole("button", { name: "Run paper-trading now" }));
    await waitFor(() => {
      expect(posts).toEqual(["paper-trading"]);
    });
  });

  it("explains a job from an alert and flags numbers the facts lack", async () => {
    backend();
    const asked: unknown[] = [];
    server.use(
      http.post("*/api/v1/operations/explain", async ({ request }) => {
        asked.push(await request.json());
        return HttpResponse.json({
          subject: "eod-candles",
          answer: "What happened: run failed. Likely cause: benchmark SAMPLE has no candle. Retry in 45 min.",
          facts: ["Job eod-candles: loads bars", "Run #41: FAILED"],
          unverifiedNumbers: ["45"],
          model: "synthetic-model",
          tier: "LOCAL",
          generatedAt: "2026-12-03T17:31:00Z",
        });
      }),
    );
    renderApp("/v2/operations");
    const user = userEvent.setup();

    const alerts = await screen.findByRole("region", { name: "Alerts" });
    await user.click(within(alerts).getByRole("button", { name: "Explain eod-candles" }));

    const answer = await screen.findByRole("region", { name: "Explanation of eod-candles" });
    expect(asked).toEqual([{ job: "eod-candles" }]);
    expect(within(answer).getByText(/Likely cause/)).toBeInTheDocument();
    expect(within(answer).getByRole("note")).toHaveTextContent("45");
    expect(within(answer).getByText(/Facts given to the model \(2\)/)).toBeInTheDocument();
  });

  it("asks the ops copilot a suggested question", async () => {
    backend();
    const asked: unknown[] = [];
    server.use(
      http.post("*/api/v1/operations/ask", async ({ request }) => {
        asked.push(await request.json());
        return HttpResponse.json({
          subject: null,
          answer: "eod-candles failed at 19:30 IST.",
          facts: ["Alert FAIL: eod-candles failed"],
          unverifiedNumbers: [],
          model: "synthetic-model",
          tier: "LOCAL",
          generatedAt: "2026-12-03T17:31:00Z",
        });
      }),
    );
    renderApp("/v2/operations");
    const user = userEvent.setup();

    const panel = await screen.findByRole("region", { name: "Ops copilot" });
    await user.click(within(panel).getByRole("button", { name: "What failed today, and why?" }));

    const answer = await within(panel).findByRole("region", { name: "Copilot answer" });
    expect(asked).toEqual([{ question: "What failed today, and why?" }]);
    expect(within(answer).getByText("eod-candles failed at 19:30 IST.")).toBeInTheDocument();
    expect(within(answer).queryByRole("note")).not.toBeInTheDocument();
  });

  it("is in the V2 navigation", async () => {
    backend();
    renderApp("/v2/operations");
    expect(await screen.findByRole("link", { name: /Operations Center/ })).toHaveAttribute(
      "href",
      "/v2/operations",
    );
  });
});

it("publishes shared thresholds and restores a prior revision", async () => {
  backend();
  const url = "/api/v1/operations/configuration";
  const first = {
    scope: "monitoring",
    revision: 1,
    changedAt: "2026-12-04T14:30:00Z",
    actor: "system",
    reason: "Initial settings",
    settings: {
      feedHours: 24,
      quarantine: 1,
      pipelineMinutes: 60,
      minimumTrades: 0,
      longRunMinutes: 120,
      attentionFirst: true,
    },
  };
  const versions = [first];
  server.use(
    http.get(url, () => HttpResponse.json(versions)),
    http.post(url, async ({ request }) => {
      const change = (await request.json()) as {
        expectedRevision: number;
        reason: string;
        restoreRevision?: number;
        settings?: typeof first.settings;
      };
      if (change.expectedRevision !== versions.length) return new HttpResponse(null, { status: 409 });
      const next = {
        ...first,
        revision: versions.length + 1,
        reason: change.reason,
        settings: change.restoreRevision === 1 ? first.settings : change.settings!,
      };
      versions.unshift(next);
      return HttpResponse.json(next);
    }),
  );
  const user = userEvent.setup();
  renderApp("/v2/operations");
  await user.click(await screen.findByRole("button", { name: "Configuration" }));
  const threshold = await screen.findByLabelText("Pipeline duration in minutes");
  fireEvent.change(threshold, { target: { value: "7" } });
  expect(screen.getByText("Publish changes")).toBeDisabled();
  await user.type(screen.getByLabelText("Reason for change"), "Check");
  await user.click(screen.getByText("Publish changes"));
  await user.click(await screen.findByText("Review v1"));
  await user.type(screen.getByLabelText("Reason for change"), "Undo");
  await user.click(screen.getByText("Confirm rollback"));
  expect(await screen.findByText(/Published v3/)).toBeInTheDocument();
  expect(screen.getByLabelText("Pipeline duration in minutes")).toHaveValue(60);
});

it("protects a stale draft and reloads the latest values on discard", async () => {
  backend();
  const url = "/api/v1/operations/configuration";
  let current = {
    scope: "monitoring",
    revision: 1,
    changedAt: "2026-12-04T14:30:00Z",
    actor: "system",
    reason: "Before",
    settings: { pipelineMinutes: 60 },
  };
  server.use(http.get(url, () => HttpResponse.json([current])));
  const user = userEvent.setup();
  renderApp("/v2/operations");
  await user.click(await screen.findByRole("button", { name: "Configuration" }));
  const field = await screen.findByLabelText("Pipeline duration in minutes");
  fireEvent.change(field, { target: { value: "17" } });
  fireEvent.change(screen.getByLabelText("Reason for change"), { target: { value: "Local edit" } });
  current = { ...current, revision: 2, actor: "other-owner", settings: { pipelineMinutes: 10 } };
  await user.click(screen.getByRole("button", { name: "Refresh" }));
  expect(await screen.findByText(/newer version is available/)).toBeInTheDocument();
  expect(screen.getByText("Publish changes")).toBeDisabled();
  expect(field).toHaveValue(17);
  await user.click(screen.getByText("Discard draft"));
  expect(field).toHaveValue(10);
});
it("shows disabled execution and lets an owner open learning settings", async () => {
  backend();
  const policy = {
    revision: 1,
    autoTrain: false,
    cadenceDays: 1,
    minimumSamples: 60,
    minimumInstruments: 50,
    holdoutPct: 20,
    lookbackDays: 365,
  };
  server.use(
    http.get("*/api/v1/operations/learning", () =>
      HttpResponse.json({ executionEnabled: false, policy, items: [] }),
    ),
    http.get("*/api/v1/operations/configuration", () =>
      HttpResponse.json([
        {
          scope: "learning",
          revision: 1,
          changedAt: "2026-12-04T14:30:00Z",
          actor: "system",
          reason: "Before",
          settings: policy,
        },
      ]),
    ),
  );
  const user = userEvent.setup();
  renderApp("/v2/operations");
  await user.click(await screen.findByRole("button", { name: "Learning" }));
  expect(await screen.findByText(/server has disabled jobs/)).toBeInTheDocument();
  await user.click(screen.getByText("Configure training"));
  expect(await screen.findByLabelText("Enable automatic training")).not.toBeChecked();
  fireEvent.change(screen.getByLabelText("Calendar days of history"), { target: { value: "60" } });
  expect(screen.getByText(/Choose more calendar days/)).toBeInTheDocument();
  expect(screen.getByText("Publish changes")).toBeDisabled();
});
