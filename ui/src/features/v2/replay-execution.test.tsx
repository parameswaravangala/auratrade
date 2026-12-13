import { fireEvent, screen, waitFor } from "@testing-library/react";
import { http, HttpResponse } from "msw";
import { expect, it } from "vitest";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";

it("applies one execution assumption change to both replay views", async () => {
  const session = "2026-01-05";
  const marketTime = "2026-01-05T04:00:00Z";
  const settingsSeen = { independent: [] as string[], portfolio: [] as string[] };
  server.use(
    http.get("*/api/v1/operations/simulation", () =>
      HttpResponse.json({
        state: "COMPLETED",
        scenario: null,
        speed: 10,
        observations: 15,
        latest: null,
        completedCandles: 15,
        latestCompleted: null,
        signals: [],
        publishedOpportunities: 0,
        researchPlans: [],
        alerts: [],
        error: null,
        replaySource: "UPSTOX",
        replayDate: session,
        fullMarket: true,
        marketTime,
        replayTotal: 375,
      }),
    ),
    http.get("*/api/v1/operations/simulation/performance", ({ request }) => {
      settingsSeen.independent.push(new URL(request.url).searchParams.get("slippageBps") ?? "");
      return HttpResponse.json({ session, marketTime, strategies: [] });
    }),
    http.get("*/api/v1/operations/simulation/capital", ({ request }) => {
      settingsSeen.portfolio.push(new URL(request.url).searchParams.get("slippageBps") ?? "");
      return HttpResponse.json({
        session,
        marketTime,
        eligibleSignals: 0,
        result: {
          admitted: 0,
          rejected: 0,
          closed: 0,
          open: 0,
          ambiguous: 0,
          cash: 100000,
          reservedEntryValue: 0,
          realizedNetPnl: 0,
          costs: 0,
          bookEquity: 100000,
          bookDrawdownPct: 0,
          marketValue: 0,
          unrealizedGrossPnl: 0,
          marketEquity: 100000,
          marketDrawdownPct: 0,
          equityCurve: [],
        },
      });
    }),
  );
  renderApp("/v2/market-simulation");

  const slippage = await screen.findByRole("spinbutton", { name: "Slippage per side (bps)" });
  await waitFor(() => {
    expect(settingsSeen.independent).toContain("5");
    expect(settingsSeen.portfolio).toContain("5");
  });

  fireEvent.change(slippage, { target: { value: "15" } });
  await waitFor(() => {
    expect(settingsSeen.independent).toContain("15");
    expect(settingsSeen.portfolio).toContain("15");
  });
});
