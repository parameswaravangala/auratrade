import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";

// Synthetic symbols and values only (CLAUDE.md: fixtures are synthetic).
const DISCOVERY = {
  asOf: "2026-12-01",
  source: "EOD candles",
  evaluated: 480,
  skipped: { STALE: 12, SHORT_HISTORY: 0 },
  scored: 470,
  minScore: 60,
  patternRules: [
    { id: "momentum-breakout", rule: "Synthetic breakout rule" },
    { id: "pullback-continuation", rule: "Synthetic pullback rule" },
  ],
  discovered: 2,
  candidates: [
    {
      symbol: "ACME",
      name: "Acme Cookers Limited",
      discoveryScore: 82.5,
      strategyPatterns: ["momentum-breakout", "volume-expansion"],
      availableFactors: [{ id: "trend", score: 80, weight: 0.3, evidence: "Close above 50-day average" }],
      unavailableFactors: ["sector"],
      return20d: 0.0412,
      return60d: 0.12,
      relativeStrength60d: 0.05,
      volumeRatio20d: 2.1,
      rsi14: 64.2,
      distanceFrom52wHigh: -0.01,
    },
    {
      symbol: "ZETA",
      name: "Zeta Fabrics Limited",
      discoveryScore: 61,
      strategyPatterns: ["pullback-continuation"],
      availableFactors: [],
      unavailableFactors: [],
      return20d: -0.02,
      return60d: null,
      relativeStrength60d: -0.03,
      volumeRatio20d: null,
      rsi14: null,
      distanceFrom52wHigh: null,
    },
  ],
};

const SIGNAL = {
  id: 1,
  instrumentId: 7,
  symbol: "ACME",
  name: "Acme Cookers Limited",
  signalType: "VWAP_RECLAIM",
  candleTime: "2026-12-02T04:05:00Z",
  sessionDate: "2026-12-02",
  close: 101.25,
  observedVwap: 100.9,
  referencePrice: 100.5,
  relativeVolume: 1.6,
  score: 71,
  rationale: "Reclaimed VWAP on volume",
  state: "CONFIRMED",
  version: 1,
  createdAt: "2026-12-02T04:05:00Z",
  updatedAt: "2026-12-02T04:06:00Z",
};

describe("V2 opportunity radar", () => {
  it("shows backend discovery and intraday data, never static samples", async () => {
    server.use(
      http.get("*/dev/discovery", () => HttpResponse.json(DISCOVERY)),
      http.get("*/api/v1/opportunities/intraday", () => HttpResponse.json([SIGNAL])),
      http.get("*/dev/selection", () => HttpResponse.json({ message: "down" }, { status: 503 })),
    );
    renderApp("/v2/opportunities");

    const summary = await screen.findByRole("region", { name: "Discovery summary" });
    expect(await within(summary).findByText("480")).toBeInTheDocument();
    const researchStatus = screen.getByRole("region", { name: "Research status" });
    expect(researchStatus).toHaveTextContent("Research ranking only");
    expect(researchStatus).toHaveTextContent("Not a validated strategy or trade approval");
    expect(within(summary).getByText("UNAVAILABLE")).toBeInTheDocument();
    expect(screen.getByLabelText("Data source")).toHaveTextContent("as of 2026-12-01");

    // The top candidate is selected, with its evidence and the signal candle close (09:35 IST).
    const detail = screen.getByRole("complementary", { name: "Candidate detail" });
    expect(within(detail).getByRole("heading", { name: "ACME" })).toBeInTheDocument();
    expect(within(detail).getByText("Close above 50-day average")).toBeInTheDocument();
    expect(await within(detail).findByText("₹101.25")).toBeInTheDocument();
    expect(within(detail).getByText(/09:35 IST/)).toBeInTheDocument();

    expect(screen.queryByText("RELIANCE")).not.toBeInTheDocument();
  });

  it("filters by pattern and switches to the list view", async () => {
    const user = userEvent.setup();
    server.use(
      http.get("*/dev/discovery", () => HttpResponse.json(DISCOVERY)),
      http.get("*/dev/selection", () => HttpResponse.json({ message: "down" }, { status: 503 })),
      http.get("*/api/v1/opportunities/intraday", () => HttpResponse.json([])),
    );
    renderApp("/v2/opportunities");

    await user.click(await screen.findByLabelText(/Pullback continuation \(1\)/));
    const map = screen.getByRole("group", { name: "Opportunity map" });
    expect(within(map).getByRole("button", { name: /ZETA/ })).toBeInTheDocument();
    expect(within(map).queryByRole("button", { name: /ACME/ })).not.toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "List view" }));
    const list = screen.getByRole("region", { name: "Candidate list" });
    expect(within(list).getByText("ZETA")).toBeInTheDocument();
    expect(within(list).getByText("-2.00%")).toBeInTheDocument();
    expect(screen.getByText("No intraday signals this session.")).toBeInTheDocument();
  });
});
