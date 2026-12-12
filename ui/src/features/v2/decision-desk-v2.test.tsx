import { screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import type { DecisionBrief, Freshness } from "@/api/schemas";
import { PROPOSED } from "@/test/fixtures";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";

// Synthetic symbols and values only (CLAUDE.md: fixtures are synthetic).
const DEADLINE = "2099-11-27T03:45:00Z";

const BRIEF: DecisionBrief = {
  accountId: 1,
  accountName: "rs-paper",
  dataAsOf: "2026-11-26",
  fillDate: "2026-11-27",
  decideBy: DEADLINE,
  cash: 812345.5,
  equity: 1012345.5,
  orders: [
    {
      orderId: 11,
      symbol: "ACME",
      side: "BUY",
      reason: "ENTRY",
      quantity: 120,
      referencePrice: 450,
      value: 54000,
      estimatedCosts: 64.1,
      stopPrice: 410.5,
      riskToStop: 4740,
      riskPctOfEquity: 0.47,
      avgTradedValue: 2000000,
      pctOfTradedValue: 2.7,
      large: true,
      decideBy: DEADLINE,
      status: "PROPOSED",
    },
    {
      orderId: 12,
      symbol: "NOVA",
      side: "SELL",
      reason: "STOP",
      quantity: 40,
      referencePrice: 98.5,
      value: 3940,
      estimatedCosts: 20.5,
      stopPrice: null,
      riskToStop: null,
      riskPctOfEquity: null,
      avgTradedValue: null,
      pctOfTradedValue: null,
      large: false,
      decideBy: DEADLINE,
      status: "PROPOSED",
    },
  ],
  totals: {
    approved: 0,
    buys: 1,
    sells: 1,
    buyValue: 54000,
    sellValue: 3940,
    estimatedCosts: 84.6,
    riskAdded: 4740,
    riskAddedPctOfEquity: 0.47,
    cashAfter: 762200.9,
    investedPctAfter: 24.71,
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
      lastClose: 100,
      lastSession: "2026-11-26",
      marketValue: 4000,
      unrealisedPnl: -812.4,
      stopPrice: 99,
      distanceToStopPct: 1,
      sessionsHeld: 4,
      exitProposed: true,
    },
  ],
  warnings: [
    { code: "LARGE_VS_TRADED_VALUE", message: "BUY ACME is 2.7% of its 20-session average traded value" },
  ],
};

const FRESHNESS: Freshness = {
  asOf: "2026-11-26T15:00:00Z",
  expectedSession: "2026-11-26",
  eodCutoff: "19:00",
  source: "upstox",
  latestSession: "2026-11-26",
  sessionsBehind: 0,
  shares: { total: 10, current: 10, behind: {}, noData: 0, mostBehind: [] },
  benchmarks: [],
  otherSources: [],
};

function withBrief(brief: DecisionBrief = BRIEF) {
  const proposed = PROPOSED.map((o) => ({ ...o, decideBy: DEADLINE }));
  server.use(
    http.get("*/api/v1/paper/accounts/:id/decision-brief", () => HttpResponse.json(brief)),
    http.get("*/api/v1/marketdata/freshness", () => HttpResponse.json(FRESHNESS)),
    http.get("*/api/v1/paper/accounts/:id", async () => {
      const { PAPER_VIEW } = await import("@/test/fixtures");
      return HttpResponse.json({ ...PAPER_VIEW, proposed });
    }),
  );
}

describe("Decision Desk (V2)", () => {
  it("shows the batch totals, the liquidity flag and the holdings closest to stop", async () => {
    withBrief();
    renderApp("/v2/decision-desk");

    const totals = await screen.findByRole("region", { name: "After the next fills" });
    expect(within(totals).getByText("Risk added")).toBeInTheDocument();
    expect(within(totals).getByText("0.47% of equity")).toBeInTheDocument();
    expect(within(totals).getByText("1 → 1")).toBeInTheDocument();

    expect(
      await screen.findByText(/BUY ACME is 2.7% of its 20-session average traded value/),
    ).toBeInTheDocument();
    const acme = await screen.findByRole("listitem", { name: /Proposed BUY 120 ACME/ });
    expect(within(acme).getByText(/large for this share/)).toBeInTheDocument();

    const positions = screen.getByRole("region", { name: "Open positions" });
    const row = within(positions).getByRole("row", { name: /NOVA/ });
    expect(within(row).getByText("exit proposed")).toBeInTheDocument();
    expect(within(row).getByText("1.0%")).toBeInTheDocument();

    expect(screen.getByText("up to date")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: /Decision Desk/ })).toHaveAttribute("href", "/v2/decision-desk");
  });

  it("keeps approved orders waiting to fill in the totals and links shares to the V2 stock page", async () => {
    const approved = { ...BRIEF.orders[0]!, status: "APPROVED" as const };
    withBrief({
      ...BRIEF,
      orders: [approved, BRIEF.orders[1]!],
      totals: { ...BRIEF.totals, approved: 1 },
    });
    renderApp("/v2/decision-desk");
    const note = await screen.findByLabelText("What the totals include");
    expect(note).toHaveTextContent("1 approved order(s) waiting to fill, plus every proposal as if approved");
    expect(note).toHaveTextContent("Waiting to fill: BUY 120 ACME");

    const acme = await screen.findByRole("listitem", { name: /Proposed BUY 120 ACME/ });
    expect(within(acme).getByRole("link", { name: "ACME" })).toHaveAttribute("href", "/v2/stocks/ACME");
  });

  it("explicitly approves a stored swing plan at its allowed quantity", async () => {
    withBrief();
    const user = userEvent.setup();
    const bodies: unknown[] = [];
    server.use(
      http.get("*/api/v1/paper/orders/11/strategy-plans", () =>
        HttpResponse.json([
          {
            runId: 37,
            strategy: "momentum-breakout",
            version: "1.2.0",
            entryRule: "BUY_STOP",
            entry: 451,
            entryCap: 454,
            stop: 415,
            targets: [487],
            invalidation: 440,
            holdSessions: 10,
            lastEntrySession: "2026-11-30",
            maxShares: 80,
          },
        ]),
      ),
      http.post("*/api/v1/paper/orders/11/approve", async ({ request }) => {
        bodies.push(await request.json());
        return HttpResponse.json({ ...PROPOSED[0], status: "APPROVED" });
      }),
    );
    renderApp("/v2/decision-desk");
    const acme = await screen.findByRole("listitem", { name: /Proposed BUY 120 ACME/ });
    await user.click(within(acme).getByRole("button", { name: "Approve…" }));
    await user.click(within(acme).getByRole("button", { name: "View strategy plans" }));
    await user.selectOptions(await within(acme).findByLabelText("Execution plan"), "37");
    expect(within(acme).getByText(/Buy stop ₹451/)).toHaveTextContent("Targets ₹487");
    expect(within(acme).getByLabelText("Quantity (1 to 80)")).toHaveValue(80);
    await user.click(within(acme).getByRole("button", { name: "Approve BUY 80 ACME" }));
    await waitFor(() => {
      expect(bodies).toEqual([{ note: "", quantity: 80, strategyRunId: 37 }]);
    });
  });

  it("marks cash going below zero", async () => {
    withBrief({ ...BRIEF, totals: { ...BRIEF.totals, cashAfter: -5000 } });
    renderApp("/v2/decision-desk");
    const totals = await screen.findByRole("region", { name: "After the next fills" });
    expect(within(totals).getByText("-₹5,000")).toHaveClass("dd-down");
  });
});
