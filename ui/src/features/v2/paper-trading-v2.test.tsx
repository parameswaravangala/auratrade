import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it, vi } from "vitest";
import type { DecisionBrief, PaperPerformance } from "@/api/schemas";
import { PAPER_VIEW } from "@/test/fixtures";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";

// Lightweight Charts draws on canvas, which jsdom lacks.
vi.mock("./EquityVsNiftyChart", () => ({
  EquityVsNiftyChart: ({ points }: { points: unknown[] }) => (
    <div data-testid="equity-vs-nifty">{points.length} points</div>
  ),
}));

// Synthetic symbols and values only (CLAUDE.md: fixtures are synthetic).
const PERFORMANCE: PaperPerformance = {
  accountId: 1,
  summary: {
    startedOn: "2026-11-20",
    asOf: "2026-11-26",
    sessions: 3,
    initialCapital: 1000000,
    equity: 1012345.5,
    pnl: 12345.5,
    returnPct: 1.23,
    niftyReturnPct: -0.5,
    excessPct: 1.73,
    maxDrawdownPct: -1.2,
    currentDrawdownPct: 0,
  },
  curve: [
    { date: "2026-11-24", equity: 1001000, accountIndex: 100.1, niftyIndex: 100, positions: 1 },
    { date: "2026-11-25", equity: 1004200, accountIndex: 100.42, niftyIndex: 99.8, positions: 2 },
    { date: "2026-11-26", equity: 1012345.5, accountIndex: 101.23, niftyIndex: 99.5, positions: 2 },
  ],
  trades: {
    closed: 2,
    wins: 1,
    losses: 1,
    winRatePct: 50,
    averageWin: 3000,
    averageLoss: -1000,
    expectancy: 1000,
    profitFactor: 3,
    netPnl: 2000,
    costs: 120.5,
    averageSessionsHeld: 6.5,
    byExitReason: [
      { reason: "STOP", trades: 1, netPnl: -1000 },
      { reason: "TIME", trades: 1, netPnl: 3000 },
    ],
  },
  criteria: [
    {
      id: "duration",
      title: "Paper period",
      target: "at least 12 months (until 2027-11-20)",
      current: "6 days of 365",
      progressPct: 1.64,
      status: "IN_PROGRESS",
    },
    {
      id: "beat-nifty",
      title: "Beat Nifty 50 after costs",
      target: "return above Nifty 50 over the same period",
      current: "+1.23% vs Nifty -0.5% so far (+1.73 points)",
      progressPct: null,
      status: "IN_PROGRESS",
    },
    {
      id: "backtest",
      title: "Close to the backtest",
      target: "paper results within reach of the backtest for the same period",
      current: "not measured yet",
      progressPct: null,
      status: "NOT_MEASURED",
    },
  ],
  eligible: false,
  versions: [],
};

const BRIEF: DecisionBrief = {
  accountId: 1,
  accountName: "rs-paper",
  dataAsOf: "2026-11-26",
  fillDate: null,
  decideBy: null,
  cash: 812345.5,
  equity: 1012345.5,
  orders: [],
  totals: {
    approved: 0,
    buys: 0,
    sells: 0,
    buyValue: 0,
    sellValue: 0,
    estimatedCosts: 0,
    riskAdded: 0,
    riskAddedPctOfEquity: 0,
    cashAfter: 812345.5,
    investedPctAfter: 19.75,
    positionsNow: 1,
    positionsAfter: 1,
    maxPositions: 10,
  },
  positions: [
    {
      symbol: "NOVA",
      quantity: 40,
      entryPrice: 120,
      entryDate: "2026-11-21",
      lastClose: 125,
      lastSession: "2026-11-26",
      marketValue: 5000,
      unrealisedPnl: 187.6,
      stopPrice: 99,
      distanceToStopPct: 20.8,
      sessionsHeld: 4,
      exitProposed: false,
    },
  ],
  warnings: [],
};

function withData() {
  server.use(
    http.get("*/api/v1/paper/accounts/:id/performance", () => HttpResponse.json(PERFORMANCE)),
    http.get("*/api/v1/paper/accounts/:id/decision-brief", () => HttpResponse.json(BRIEF)),
    http.get("*/api/v1/paper/accounts/:id/live-valuation", () => HttpResponse.json({}, { status: 503 })),
  );
}

describe("Paper Trading (V2)", () => {
  it("uses the account ledger for entry and exit counts and names the actual fill in the timeline", async () => {
    withData();
    const buy = PAPER_VIEW.proposed[0];
    server.use(
      http.get("*/api/v1/paper/accounts/:id/activity", () =>
        HttpResponse.json({
          session: "2026-11-27",
          health: {
            accountStatus: "ACTIVE",
            strategy: "52w-high-breakout",
            lastEvaluationAt: "2026-11-26T14:45:00Z",
            lastEvaluationSession: "2026-11-26",
            schedulerStatus: "SCHEDULED",
            nextScheduledCheck: "2026-11-27T14:45:00Z",
            lastSchedulerTrigger: null,
            lastRunStatus: "SUCCEEDED",
            lastRunAt: "2026-11-26T14:45:00Z",
            feedStatus: "CONNECTED_STALE",
            lastFeedTick: "2026-11-27T04:30:00Z",
          },
          orders: [
            { ...buy, status: "FILLED", fillPrice: 101.2, fillBasis: "STRATEGY_ENTRY_TRADE" },
            { ...buy, id: 22, symbol: "PENDING", status: "APPROVED" },
            {
              ...buy,
              id: 23,
              symbol: "NOVA",
              status: "FILLED",
              side: "SELL",
              reason: "STOP",
              fillPrice: 203.7,
              fillBasis: "STRATEGY_STOP",
            },
          ],
          events: [
            {
              id: 75,
              at: "2026-11-26T14:45:00Z",
              actor: "paper-evaluation",
              action: "PAPER_EVALUATED",
              targetType: "PAPER_ACCOUNT",
              targetId: "1",
              accountId: 1,
              details: {
                session: "2026-11-26",
                horizon: "SWING",
                strategy: "52w-high-breakout",
                evaluated: 10,
                matched: 2,
                entryOrders: [11, 22],
                exitOrders: [],
              },
            },
            {
              id: 77,
              at: "2026-11-27T04:36:12Z",
              actor: "paper-execution",
              action: "ORDER_FILLED",
              targetType: "PAPER_ORDER",
              targetId: "23",
              accountId: 1,
              details: {
                price: 203.7,
                quantity: 10,
                netPnl: -67,
                basis: "STRATEGY_STOP",
                observedAt: "2026-11-27T04:36:10Z",
                observation: 204.2,
                conditionPrice: 205,
                entryOrderId: 11,
              },
            },
            {
              id: 76,
              at: "2026-11-27T04:35:00Z",
              actor: "owner",
              action: "RECOMMENDATION_DECISION_PREVIEW",
              targetType: "PAPER_ACCOUNT",
              targetId: "1",
              accountId: 1,
              details: {
                preview: {
                  decisions: [
                    {
                      candidate: {
                        recommendationId: 55,
                        revision: 2,
                        symbol: "ACME",
                        strategy: "Example",
                        version: "1",
                      },
                      outcome: "BLOCKED",
                      reason: "EXPIRED",
                    },
                  ],
                },
              },
            },
          ],
        }),
      ),
    );
    renderApp("/v2/paper");
    await userEvent.click(await screen.findByRole("tab", { name: "Activity" }));
    const activity = await screen.findByRole("region", { name: "Paper session activity" });
    expect(await within(activity).findByText("1 of 2 entry orders filled")).toBeInTheDocument();
    expect(within(activity).getByText("Last account evaluation")).toBeInTheDocument();
    expect(within(activity).getByText("Data session 2026-11-26")).toBeInTheDocument();
    expect(within(activity).getByText("connected stale")).toBeInTheDocument();
    await userEvent.click(within(activity).getByText(/10 stocks evaluated/));
    expect(within(activity).getByText(/2 approved · 1 waiting · 1 entry filled · 0 unfilled/)).toBeVisible();

    expect(within(activity).getByText(/NOVA exit filled at ₹203.70/)).toBeInTheDocument();
    expect(within(activity).getByText(/10 shares · Realised/)).toBeInTheDocument();
    expect(within(activity).getByText(/10:06:12 IST/)).toBeInTheDocument();
    expect(within(activity).getByText(/Condition ₹205.00 · Entry order #11/)).toBeInTheDocument();
    expect(
      within(activity).getByText("Recommendation preview · 0 of 1 eligible for further review"),
    ).toBeInTheDocument();
    await userEvent.selectOptions(within(activity).getByLabelText("Activity type"), "ORDER_FILLED");
    expect(within(activity).queryByText(/Recommendation preview · 0 of 1/)).not.toBeInTheDocument();
    expect(within(activity).getByText(/NOVA exit filled at ₹203.70/)).toBeInTheDocument();
  });

  it("shows the account against Nifty and the go-live progress", async () => {
    withData();
    renderApp("/v2/paper");

    const summary = await screen.findByRole("region", { name: "Account summary" });
    expect(within(summary).getByText("₹12,346")).toBeInTheDocument();
    expect(within(summary).getByText("+1.73% pts")).toBeInTheDocument();
    expect(screen.getByTestId("equity-vs-nifty")).toHaveTextContent("3 points");

    const goLive = screen.getByRole("region", { name: "Go-live criteria" });
    expect(within(goLive).getByText("not eligible yet")).toBeInTheDocument();
    const backtest = within(goLive).getByRole("listitem", { name: "Close to the backtest" });
    expect(within(backtest).getByText("not measured")).toBeInTheDocument();
    expect(within(goLive).getByRole("progressbar", { name: "Paper period progress" })).toHaveAttribute(
      "aria-valuenow",
      "1.64",
    );

    // Pending proposals link to the Decision Desk.
    expect(await screen.findByRole("link", { name: /order\(s\) to decide/ })).toHaveAttribute(
      "href",
      "/v2/decision-desk?account=1",
    );
    expect(screen.getByRole("link", { name: /Paper Trading/ })).toHaveAttribute("href", "/v2/paper");
  });

  it("lists holdings with their distance to stop and switches to closed-trade statistics", async () => {
    withData();
    renderApp("/v2/paper");
    const row = await screen.findByRole("row", { name: /NOVA/ });
    expect(within(row).getByText("20.8%")).toBeInTheDocument();
    expect(within(row).getByText("4 / 120")).toBeInTheDocument();

    await userEvent.click(screen.getByRole("tab", { name: "Closed trades" }));
    const stats = await screen.findByLabelText("Trade statistics");
    expect(within(stats).getByText("50.0%")).toBeInTheDocument();
    expect(within(stats).getByText("3.00")).toBeInTheDocument();
    expect(screen.getByText(/Stop reached 1/)).toBeInTheDocument();
  });

  it("shows the marked value, day and total P&L, and the holding's planned prices", async () => {
    withData();
    server.use(
      http.get("*/api/v1/paper/accounts/:id/live-valuation", () =>
        HttpResponse.json({
          accountId: 1,
          status: "LIVE",
          asOf: "2026-11-26T04:30:00Z",
          positions: 1,
          freshQuotes: 1,
          investedValue: 4812.4,
          marketValue: 5200,
          unrealisedPnl: 387.6,
          holdings: [
            {
              instrumentId: 1,
              symbol: "NOVA",
              quantity: 40,
              entryPrice: 120,
              investedValue: 4812.4,
              stopPrice: 99,
              entryDate: "2026-11-21",
              sessionsHeld: 4,
              lastPrice: 130,
              marketValue: 5200,
              unrealisedPnl: 387.6,
              returnPct: 8.05,
              exchangeTime: "2026-11-26T04:30:00Z",
              receivedAt: "2026-11-26T04:30:00Z",
              quoteAgeMs: 0,
              cumulativeVolume: 100,
              freshness: "LIVE",
              markPrice: 130,
              markBasis: "LIVE",
              markSession: "2026-11-26",
              currentValue: 5200,
              dayPnl: 200,
              dayReturnPct: 4,
              totalPnl: 387.6,
              totalReturnPct: 8.05,
              proposedEntryReference: 119,
              approvedExitLimit: 135,
              exitStatus: "APPROVED",
            },
          ],
        }),
      ),
    );
    renderApp("/v2/paper");
    const row = await screen.findByRole("row", { name: /NOVA/ });
    expect(await within(row).findByText("4.00%")).toBeInTheDocument();
    expect(within(row).getByText("8.05%")).toBeInTheDocument();
    expect(within(row).getByText("₹5,200.00")).toBeInTheDocument();
    expect(within(row).getByText("₹387.60")).toBeInTheDocument();
    expect(within(row).getByText("Live · 10:00 IST")).toBeInTheDocument();
    expect(within(row).getByText(/Proposed ref.*119/)).toBeInTheDocument();
    expect(within(row).getByText("Awaiting exit fill")).toBeInTheDocument();
  });

  it("distinguishes an approved limit from a session fill and shows when it was recorded", async () => {
    withData();
    server.use(
      http.get("*/api/v1/paper/accounts/:id/orders", () =>
        HttpResponse.json([
          { ...PAPER_VIEW.proposed[0], status: "APPROVED", sessionLimit: true },
          {
            ...PAPER_VIEW.proposed[0],
            id: 99,
            symbol: "NOVA",
            status: "FILLED",
            fillPrice: 120,
            filledAt: "2026-11-27T04:30:00Z",
            fillBasis: "SESSION_OPEN_SNAPSHOT",
          },
        ]),
      ),
    );
    renderApp("/v2/paper");
    await userEvent.click(await screen.findByRole("tab", { name: "Orders" }));
    const pending = await screen.findByRole("row", { name: /ACME/ });
    expect(within(pending).getByText("Awaiting limit price")).toBeInTheDocument();
    const filled = screen.getByRole("row", { name: /NOVA/ });
    expect(within(filled).getByText(/10:00 IST · Session open/)).toBeInTheDocument();
  });
});
