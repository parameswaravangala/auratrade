import { screen, within } from "@testing-library/react";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";

// Synthetic index levels and counts only (CLAUDE.md: fixtures are synthetic).
const quote = (symbol: string, label: string, close: number, changePct: number) => ({
  symbol,
  label,
  loaded: true,
  session: "2026-12-02",
  close,
  change: 1,
  changePct,
  spark: [close - 2, close - 1, close],
});

const OVERVIEW = {
  session: "2026-12-02",
  market: "CLOSED",
  computedAt: "2026-12-02T14:00:00Z",
  source: "FAKE",
  indices: [
    quote("NIFTY", "NIFTY 50", 1234.5, 0.5),
    { ...quote("BANKNIFTY", "BANK NIFTY", 0, 0), loaded: false, close: null, changePct: null, spark: [] },
  ],
  volatility: quote("INDIA VIX", "INDIA VIX", 12.3, -1.25),
  breadth: {
    session: "2026-12-02",
    advances: 30,
    declines: 10,
    unchanged: 0,
    skipped: 0,
    aboveSma50: 25,
    withSma50: 40,
    advancingPct: 75,
    aboveSma50Pct: 62.5,
  },
  sectors: [
    {
      label: "Alpha",
      symbol: "ALPHA",
      loaded: true,
      session: "2026-12-02",
      changePct: 1.2,
      change5Pct: 2,
      aboveEma50: true,
    },
    {
      label: "Beta",
      symbol: "BETA",
      loaded: true,
      session: "2026-12-02",
      changePct: -0.4,
      change5Pct: -1,
      aboveEma50: false,
    },
  ],
  regime: {
    label: "BULLISH",
    evidence: "synthetic",
    conditions: [
      { id: "index_above_ema20", label: "NIFTY above 20 EMA", met: true, evidence: "x" },
      { id: "breadth", label: "Broad participation", met: false, evidence: "y" },
      { id: "volatility", label: "Volatility under control", met: null, evidence: "z" },
    ],
    met: 1,
    known: 2,
    total: 3,
  },
  story: {
    headline: "Synthetic headline: Alpha leads",
    body: "Synthetic body from code.",
    tags: [
      { label: "BULLISH", tone: "positive" },
      { label: "Alpha leads", tone: "positive" },
    ],
  },
  caveats: ["Synthetic caveat."],
};

describe("V2 intelligence center", () => {
  it("shows the market overview: ticker, regime conditions, story, indices, sectors, breadth", async () => {
    server.use(http.get("*/api/v1/market/overview", () => HttpResponse.json(OVERVIEW)));
    renderApp("/v2/intelligence-center");

    expect(await screen.findByText("Synthetic headline: Alpha leads")).toBeInTheDocument();
    expect(screen.getByText("Synthetic body from code.")).toBeInTheDocument();
    expect(screen.getByText("Market closed")).toBeInTheDocument();

    // A count of checks with data, never a probability.
    expect(screen.getByText("1 / 2")).toBeInTheDocument();
    expect(screen.getByText("50%")).toBeInTheDocument();
    expect(screen.getByText("Broad participation").closest("li")).toHaveClass("unmet");
    expect(screen.getByText("Volatility under control").closest("li")).toHaveClass("unknown");

    // Header ticker: EOD closes; an index that is not loaded says so.
    const ticker = document.querySelector(".ic-tickers") as HTMLElement;
    expect(within(ticker).getByText("1,234.50")).toBeInTheDocument();
    expect(within(ticker).getByText("+0.50%")).toBeInTheDocument();
    expect(within(ticker).getByText("-1.25%")).toBeInTheDocument();
    expect(within(ticker).getByText("Not loaded")).toBeInTheDocument();

    expect(screen.getByRole("img", { name: "NIFTY 50: last 3 sessions" })).toBeInTheDocument();
    expect(screen.getByText("+1.20%")).toBeInTheDocument();
    expect(screen.getByText("-0.40%")).toBeInTheDocument();
    expect(screen.getByRole("img", { name: "75% of shares advancing" })).toBeInTheDocument();
    expect(screen.getByText("30 Advances")).toBeInTheDocument();
    expect(screen.getByText(/Synthetic caveat\./)).toBeInTheDocument();
  });

  it("says when the overview is unavailable instead of showing numbers", async () => {
    server.use(
      http.get("*/api/v1/market/overview", () =>
        HttpResponse.json({ detail: "NIFTY has no stored daily candles" }, { status: 409 }),
      ),
    );
    renderApp("/v2/intelligence-center");

    expect(await screen.findByText("Market story unavailable")).toBeInTheDocument();
    expect(screen.getByText("Market overview unavailable")).toBeInTheDocument();
  });
});
