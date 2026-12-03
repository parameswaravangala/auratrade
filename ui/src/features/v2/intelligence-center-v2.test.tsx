import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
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

const stat = (tag: string, hitRatePct: number) => ({
  tag,
  hitRatePct,
  meanExcessPct: 0.5,
  medianExcessPct: 0.1,
  samples: 100,
});

const card = (rank: number, symbol: string, tags: string[], extra: object) => ({
  rank,
  previousRank: null,
  rankChange: null,
  newToday: false,
  symbol,
  name: `${symbol} Synthetic Ltd`,
  score: 70,
  tags,
  price: { session: "2026-12-02", close: 100.5, change: 1, changePct: 1.01, spark: [98, 99, 100.5] },
  bestTag: null,
  factors: [{ id: "trend", score: 10, evidence: "synthetic trend" }],
  unavailableFactors: [],
  return20d: null,
  relativeStrength60d: null,
  volumeRatio20d: null,
  rsi14: null,
  distanceFrom52wHigh: null,
  ...extra,
});

const BOARD = {
  session: "2026-12-02",
  previousSession: "2026-12-01",
  computedAt: "2026-12-02T14:00:00Z",
  source: "FAKE",
  engine: {
    scanned: 200,
    scored: 150,
    qualified: 20,
    minScore: 60,
    newToday: 4,
    tagCounts: { "momentum-breakout": 3, "pullback-continuation": 7 },
  },
  cards: [
    card(1, "AAA", ["pullback-continuation"], {
      previousRank: 4,
      rankChange: 3,
      bestTag: stat("pullback-continuation", 50.4),
    }),
    card(2, "BBB", ["momentum-breakout"], { newToday: true, price: null }),
    card(3, "CCC", ["momentum-breakout"], { previousRank: 1, rankChange: -2 }),
  ],
  evidence: {
    study: {
      name: "Synthetic study",
      period: "2020-01-01 to 2020-12-31",
      horizonSessions: 20,
      measure: "share of signals that beat NIFTY",
      reference: "docs/research/synthetic.md",
    },
    control: stat("all-eligible", 46.1),
    tags: { "pullback-continuation": stat("pullback-continuation", 50.4) },
  },
  caveats: ["Synthetic board caveat."],
};

describe("V2 intelligence center", () => {
  it("shows opportunity cards with price, rank change and measured tag hit rate", async () => {
    server.use(
      http.get("*/api/v1/market/overview", () => HttpResponse.json(OVERVIEW)),
      http.get("*/api/v1/market/opportunities", () => HttpResponse.json(BOARD)),
    );
    renderApp("/v2/intelligence-center");

    const first = (await screen.findByText("AAA")).closest("button") as HTMLElement;
    expect(within(first).getByText("₹100.50")).toBeInTheDocument();
    expect(within(first).getByText("+1.01%")).toBeInTheDocument();
    expect(within(first).getByText("▲ 3 ranks")).toBeInTheDocument();
    expect(within(first).getByText("50.4%")).toBeInTheDocument();
    expect(
      within(first).getByText("pullback-continuation beat NIFTY in 50.4% of past signals (all shares 46.1%)"),
    ).toBeInTheDocument();
    expect(within(first).getByRole("img", { name: "AAA: last 3 sessions" })).toBeInTheDocument();

    const second = screen.getByText("BBB").closest("button") as HTMLElement;
    expect(within(second).getByText("New today")).toBeInTheDocument();
    expect(within(second).getByText("No stored close")).toBeInTheDocument();
    expect(within(second).getByText("No measured history for these tags")).toBeInTheDocument();
    expect(screen.getByText("▼ 2 ranks")).toBeInTheDocument();

    // Engine counts come from the board, never made up.
    expect(screen.getByText("Stocks scanned")).toBeInTheDocument();
    expect(screen.getByText("not qualified yesterday")).toBeInTheDocument();
    expect(screen.getByText(/Synthetic board caveat/)).toBeInTheDocument();

    // The pullback filter keeps only cards with that tag.
    await userEvent.click(screen.getByRole("button", { name: /Pullbacks/ }));
    expect(screen.queryByText("BBB")).not.toBeInTheDocument();
    expect(screen.getByText("AAA")).toBeInTheDocument();
  });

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
