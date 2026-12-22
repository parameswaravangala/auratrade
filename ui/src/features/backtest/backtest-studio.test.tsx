import { fireEvent, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import { http, HttpResponse } from "msw";
import { server } from "@/test/server";
import { renderApp } from "@/test/render";

describe("Backtest Studio", () => {
  it("blocks a reversed historical window", async () => {
    renderApp("/playbooks");
    await userEvent.click(await screen.findByRole("button", { name: /relative-strength-leaders/ }));
    fireEvent.change(screen.getByLabelText(/End date/), { target: { value: "2019-01-01" } });
    expect(await screen.findByText(/Start date must be/)).toBeVisible();
    expect(screen.getByRole("button", { name: /Run 1 strategy/ })).toBeDisabled();
  });
  it("keeps assumptions visible when execution is disabled", async () => {
    server.use(
      http.get("*/dev/screener/screens", () =>
        HttpResponse.json(
          { status: 404, detail: "No static resource dev/screener/screens." },
          { status: 404 },
        ),
      ),
    );
    renderApp("/playbooks");
    expect(await screen.findByRole("button", { name: "Execution disabled" })).toBeDisabled();
    expect(screen.getByText("Simulation protocol")).toBeVisible();
  });
  it("renders the dedicated batch configuration and strategy list", async () => {
    renderApp("/playbooks");
    expect(await screen.findByRole("heading", { name: "Backtest Studio" })).toBeInTheDocument();
    expect(await screen.findByText("relative-strength-leaders")).toBeInTheDocument();
    expect(screen.getByText("Simulation protocol")).toBeInTheDocument();
  });

  it("allows selecting multiple strategies and opens the comparison workspace", async () => {
    const user = userEvent.setup();
    renderApp("/playbooks");
    await user.click(await screen.findByRole("button", { name: /relative-strength-leaders/ }));
    await user.click(screen.getByRole("button", { name: /pullback-to-50dma/ }));
    expect(screen.getByText("Selected")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Comparison & results" }));
    expect(screen.getByRole("heading", { name: "Batch comparison" })).toBeInTheDocument();
  });

  it("submits each selected strategy as an independent SSE background job", async () => {
    const user = userEvent.setup();
    const jobs = new Map<string, unknown>();
    const submitted: Array<Record<string, unknown>> = [];
    const makeJob = (id: string, displayName: string) => ({
      id,
      type: "PORTFOLIO_BACKTEST",
      displayName,
      status: "RUNNING",
      stages: [
        {
          id: "prepare",
          name: "Prepare historical data",
          sequence: 1,
          status: "completed",
          completed: 1,
          total: 1,
          message: "Loaded data",
          startedAt: "2026-11-30T09:00:00Z",
          finishedAt: "2026-11-30T09:00:01Z",
        },
        {
          id: "signal-replay",
          name: "Replay signals across the share universe",
          sequence: 2,
          status: "running",
          completed: 12,
          total: 500,
          message: "Replayed 12 of 500 shares",
          startedAt: "2026-11-30T09:00:01Z",
          finishedAt: null,
        },
        {
          id: "candidate-bars",
          name: "Load candidate price histories",
          sequence: 3,
          status: "pending",
          completed: 0,
          total: 0,
          message: null,
          startedAt: null,
          finishedAt: null,
        },
        {
          id: "portfolio-simulation",
          name: "Simulate portfolio and calculate metrics",
          sequence: 4,
          status: "pending",
          completed: 0,
          total: 0,
          message: null,
          startedAt: null,
          finishedAt: null,
        },
      ],
      currentStageId: "signal-replay",
      progressCompleted: 12,
      progressTotal: 500,
      message: "Replaying signals",
      result: null,
      error: null,
      createdAt: "2026-11-30T09:00:00Z",
      startedAt: "2026-11-30T09:00:00Z",
      finishedAt: null,
    });

    class MockEventSource {
      onopen: (() => void) | null = null;
      onerror: (() => void) | null = null;
      addEventListener() {}
      close() {}
    }
    vi.stubGlobal("EventSource", MockEventSource);

    server.use(
      http.get("*/api/v1/operations/configuration", () =>
        HttpResponse.json([
          {
            revision: 4,
            settings: {
              initialCapital: 250000,
              maxPositionPct: 15,
              slippageBps: 8,
              riskBps: 35,
              atrTenths: 18,
              maxPositions: 6,
              maxHold: 12,
              costs: true,
              regime: false,
            },
          },
        ]),
      ),
      http.post("*/dev/backtest/portfolio/jobs", async ({ request }) => {
        const body = (await request.json()) as Record<string, unknown>;
        submitted.push(body);
        const id =
          body.screen === "relative-strength-leaders"
            ? "11111111-1111-4111-8111-111111111111"
            : "22222222-2222-4222-8222-222222222222";
        const job = makeJob(id, String(body.screen));
        jobs.set(id, job);
        return HttpResponse.json(job, { status: 202 });
      }),
      http.get("*/dev/execution-jobs/:id", ({ params }) => {
        const job = jobs.get(String(params.id));
        return job ? HttpResponse.json(job) : new HttpResponse(null, { status: 404 });
      }),
    );

    renderApp("/playbooks");
    await user.click(await screen.findByRole("button", { name: /relative-strength-leaders/ }));
    await user.click(screen.getByRole("button", { name: /pullback-to-50dma/ }));

    await user.click(await screen.findByRole("button", { name: /Apply workspace preset v4/ }));
    expect(screen.getByLabelText("Risk per trade")).toHaveValue("0.35");
    expect(screen.getByLabelText("Concurrent positions")).toHaveValue("6");
    expect(screen.getByLabelText("Max holding")).toHaveValue("12");
    expect(screen.getByLabelText("Stop · ATR(14)")).toHaveValue("1.8");
    await user.click(screen.getByRole("button", { name: "Run 2 strategies in parallel" }));

    expect(
      await screen.findByRole("region", { name: "relative-strength-leaders backtest job" }),
    ).toBeInTheDocument();
    expect(await screen.findByRole("region", { name: "pullback-to-50dma backtest job" })).toBeInTheDocument();
    expect(submitted).toHaveLength(2);
    expect(submitted.map((item) => item.screen).sort()).toEqual([
      "pullback-to-50dma",
      "relative-strength-leaders",
    ]);
    expect(
      submitted.every(
        (item) =>
          item.initialCapital === 250000 &&
          item.slippageBps === 8 &&
          item.maxPositionPct === 15 &&
          item.riskPct === 0.35 &&
          item.maxHold === 12 &&
          item.maxPositions === 6 &&
          item.atrMultiple === 1.8,
      ),
    ).toBe(true);
    expect(screen.getAllByText("Replay signals across the share universe").length).toBeGreaterThan(0);
  });
});

afterEach(() => vi.unstubAllGlobals());

describe("Strategy Creation Studio", () => {
  it("has its own route and editable rule builder", async () => {
    const user = userEvent.setup();
    renderApp("/strategy-create");
    expect(await screen.findByRole("heading", { name: "Strategy Creation Studio" })).toBeInTheDocument();
    expect(screen.getByLabelText("Strategy name")).toBeInTheDocument();
    const addConditionButton = screen.getAllByRole("button", { name: "Add condition" })[0];
    if (!addConditionButton) throw new Error("Add condition button was not rendered");
    await user.click(addConditionButton);
    expect(screen.getAllByText("RSI(14)").length).toBeGreaterThan(0);
    await user.click(screen.getByRole("button", { name: "Save local draft" }));
    expect(screen.getByText(/not been persisted to the server/i)).toBeInTheDocument();
  });
});
