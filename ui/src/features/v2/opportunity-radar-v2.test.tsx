import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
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
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ["Date"], now: new Date("2026-12-02T04:10:00Z") });
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it("shows swing discovery without any intraday rows or requests", async () => {
    let intradayRequests = 0;
    server.use(
      http.get("*/dev/discovery", () => HttpResponse.json(DISCOVERY)),
      http.get("*/api/v1/opportunities/intraday", () => {
        intradayRequests++;
        return HttpResponse.json([SIGNAL]);
      }),
      http.get("*/dev/selection", () => HttpResponse.json({ message: "down" }, { status: 503 })),
    );
    renderApp("/v2/opportunities?horizon=swing");

    const summary = await screen.findByRole("region", { name: "Discovery summary" });
    expect(await within(summary).findByText("480")).toBeInTheDocument();
    const researchStatus = screen.getByRole("region", { name: "Research status" });
    expect(researchStatus).toHaveTextContent("Research ranking only");
    expect(researchStatus).toHaveTextContent("Not a validated strategy or trade approval");
    expect(within(summary).getByText("UNAVAILABLE")).toBeInTheDocument();
    expect(screen.getByLabelText("Data source")).toHaveTextContent("as of 2026-12-01");

    // The selected candidate shows evidence from the EOD ranking.
    const detail = screen.getByRole("complementary", { name: "Candidate detail" });
    expect(within(detail).getByRole("heading", { name: "ACME" })).toBeInTheDocument();
    expect(within(detail).getByText("Close above 50-day average")).toBeInTheDocument();
    expect(within(detail).queryByText("₹101.25")).not.toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Swing Opportunities" })).toHaveAttribute("aria-current", "page");
    expect(screen.queryByRole("region", { name: "Intraday opportunities" })).not.toBeInTheDocument();
    expect(intradayRequests).toBe(0);

    expect(screen.queryByText("RELIANCE")).not.toBeInTheDocument();
  });

  it("filters by pattern and switches to the list view", async () => {
    const user = userEvent.setup();
    server.use(
      http.get("*/dev/discovery", () => HttpResponse.json(DISCOVERY)),
      http.get("*/dev/selection", () => HttpResponse.json({ message: "down" }, { status: 503 })),
      http.get("*/api/v1/opportunities/intraday", () => HttpResponse.json([])),
    );
    renderApp("/v2/opportunities?horizon=swing");

    await user.click(await screen.findByLabelText(/Pullback continuation \(1\)/));
    const map = screen.getByRole("group", { name: "Opportunity map" });
    expect(within(map).getByRole("button", { name: /ZETA/ })).toBeInTheDocument();
    expect(within(map).queryByRole("button", { name: /ACME/ })).not.toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "List view" }));
    const list = screen.getByRole("region", { name: "Candidate list" });
    expect(within(list).getByText("ZETA")).toBeInTheDocument();
    expect(within(list).getByText("-2.00%")).toBeInTheDocument();
    await user.click(screen.getByRole("link", { name: "Intraday Opportunities" }));
    expect(await screen.findByText("No intraday signals this session.")).toBeInTheDocument();
    expect(screen.queryByRole("region", { name: "Candidate list" })).not.toBeInTheDocument();
  });

  it("opens an Intraday deep link independently of EOD and filters expired and earlier signals", async () => {
    const user = userEvent.setup();
    let requestedScope: string | null = null;
    let eodRequests = 0;
    server.use(
      http.get("*/dev/discovery", () => {
        eodRequests++;
        return HttpResponse.json({}, { status: 503 });
      }),
      http.get("*/api/v1/opportunities/intraday", ({ request }) => {
        requestedScope = new URL(request.url).searchParams.get("currentSession");
        return HttpResponse.json([
          SIGNAL,
          { ...SIGNAL, id: 2, symbol: "NOVA", state: "EXPIRED" },
          { ...SIGNAL, id: 3, symbol: "PAST", sessionDate: "2026-12-01" },
        ]);
      }),
      http.get("*/api/v1/marketdata/feed-status", () => HttpResponse.json({}, { status: 503 })),
    );
    renderApp("/v2/opportunities?horizon=intraday");

    const detail = await screen.findByRole("complementary", { name: "Intraday signal detail" });
    expect(await within(detail).findByText("₹101.25")).toBeInTheDocument();
    expect(within(detail).getByText(/09:35 IST/)).toBeInTheDocument();
    expect(await screen.findByText("Feed status unavailable")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Intraday Opportunities" })).toHaveAttribute(
      "aria-current",
      "page",
    );
    expect(screen.queryByRole("region", { name: "Swing opportunities" })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /NOVA|PAST/ })).not.toBeInTheDocument();
    expect(requestedScope).toBe("true");
    expect(eodRequests).toBe(0);

    await user.selectOptions(screen.getByLabelText("Signal state"), "EXPIRED");
    expect(screen.getByRole("button", { name: /NOVA/ })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /ACME|PAST/ })).not.toBeInTheDocument();
    await user.type(screen.getByLabelText("Stock symbol"), "missing");
    expect(screen.getByText("No signals match these filters.")).toBeInTheDocument();
  });

  it("labels the ranking stale when it predates the expected EOD session", async () => {
    server.use(
      http.get("*/dev/discovery", () => HttpResponse.json(DISCOVERY)),
      http.get("*/api/v1/marketdata/freshness", () =>
        HttpResponse.json({
          asOf: "2026-12-03T04:10:00Z",
          expectedSession: "2026-12-02",
          eodCutoff: "19:00",
          source: "EOD candles",
          latestSession: "2026-12-02",
          sessionsBehind: 0,
          shares: { total: 1, current: 1, behind: {}, noData: 0, mostBehind: [] },
          benchmarks: [],
          otherSources: [],
        }),
      ),
    );
    renderApp("/v2/opportunities?horizon=swing");
    expect(await screen.findByText("Stale ranking · expected 2026-12-02")).toBeInTheDocument();
  });

  it("moves an open signal out of the active view after the exchange session closes", async () => {
    vi.setSystemTime(new Date("2026-12-02T10:05:00Z"));
    const user = userEvent.setup();
    server.use(
      http.get("*/api/v1/opportunities/intraday", () => HttpResponse.json([SIGNAL])),
      http.get("*/api/v1/calendar/coverage", () =>
        HttpResponse.json({
          exchange: "NSE",
          timezone: "Asia/Kolkata",
          coveredYears: [2026],
          firstDate: "2026-01-01",
          lastDate: "2026-12-31",
          today: "2026-12-02",
          todayCovered: true,
          todayIsTradingDay: true,
          lastClosedSession: "2026-12-02",
          nextSession: "2026-12-03",
          nextYearCovered: false,
          coverageWarning: null,
          years: [],
        }),
      ),
    );
    renderApp("/v2/opportunities?horizon=intraday");
    expect(await screen.findByText("Session closed")).toBeInTheDocument();
    expect(await screen.findByText("No signals match these filters.")).toBeInTheDocument();
    await user.selectOptions(screen.getByLabelText("Signal state"), "EXPIRED");
    expect(await screen.findByText("Session expired at market close.")).toBeInTheDocument();
  });
});
