import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import type { StockOverview } from "@/api/schemas";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";
import {
  bestPlan,
  discoveryRank,
  factorRows,
  planLevels,
  riskFactors,
  sessionChange,
  similar,
  todaysChanges,
} from "./stock-detail";

// Synthetic symbols and values only (CLAUDE.md: fixtures are synthetic).
const PLAN = {
  entryType: "BUY_STOP" as const,
  trigger: 200,
  maxPrice: 202,
  validSessions: 3,
  stop: 190,
  stopReason: "3 x ATR",
  riskPerShare: 10,
  targets: [{ rMultiple: 2, fraction: 0.5, price: 220 }],
  maxHoldSessions: 60,
};

const OVERVIEW: StockOverview = {
  asOf: "2026-12-01",
  source: "upstox",
  instrumentId: 7,
  symbol: "ACME",
  name: "Acme Cookers Limited",
  indices: ["NIFTY500"],
  lastBar: { date: "2026-12-01", open: 196, high: 201, low: 195, close: 200, volume: 123456 },
  previousBar: { date: "2026-11-28", open: 190, high: 197, low: 189, close: 195, volume: 100000 },
  approvedStrategies: ["relative-strength", "momentum-breakout"],
  scoringProfile: {
    id: "balanced-swing",
    name: "Balanced Swing",
    policy: "AUTO_NORMALIZED",
    weights: {
      "momentum-breakout": 25,
      "pullback-20ema": 20,
      "relative-strength": 20,
      "high-52w-momentum": 15,
    },
  },
  regime: { regime: "BULLISH", score: 80, evidence: "NIFTY above its 200-session average" },
  selectionSkip: null,
  evaluations: [
    {
      strategy: "relative-strength@1.1.0",
      status: "PASSED",
      score: 90,
      explanation: "Leads NIFTY over 60 sessions",
      conditions: [
        {
          id: "rs",
          description: "Beats NIFTY",
          required: true,
          outcome: "PASS",
          value: 0.12,
          threshold: "> 0",
        },
      ],
      plan: PLAN,
    },
    {
      strategy: "momentum-breakout@1.1.0",
      status: "FAILED",
      score: 40,
      explanation: "No breakout",
      conditions: [
        {
          id: "vol",
          description: "Breakout volume against the 20-session average",
          required: true,
          outcome: "FAIL",
          value: 0.9,
          threshold: ">= 1.5",
        },
      ],
      plan: null,
    },
    {
      strategy: "pullback-20ema@1.1.0",
      status: "PASSED",
      score: 70,
      explanation: "Pulled back to the 20 EMA",
      conditions: [],
      plan: null,
    },
  ],
  combinedScore: 40,
  passedStrategies: ["relative-strength@1.1.0"],
  discoverySkip: null,
  discovery: {
    score: 78,
    patterns: ["momentum-breakout"],
    factors: [
      { id: "momentum-20d", score: 80, weight: 0.5, evidence: "Up 6% in 20 sessions" },
      { id: "volume-expansion", score: 76, weight: 0.5, evidence: "Volume 1.8x the 20-session average" },
    ],
    unavailableFactors: ["sector"],
    return20d: 0.06,
    return60d: 0.15,
    relativeStrength60d: 0.08,
    volumeRatio20d: 1.8,
    rsi14: 63.4,
    distanceFrom52wHigh: -0.02,
  },
};

const candidate = (symbol: string, score: number, patterns: string[]) => ({
  symbol,
  name: `${symbol} Limited`,
  discoveryScore: score,
  strategyPatterns: patterns,
  availableFactors: [],
  unavailableFactors: [],
  return20d: 0.01,
  return60d: null,
  relativeStrength60d: null,
  volumeRatio20d: null,
  rsi14: null,
  distanceFrom52wHigh: null,
});

const DISCOVERY = {
  asOf: "2026-12-01",
  source: "upstox",
  evaluated: 400,
  skipped: {},
  scored: 390,
  minScore: 60,
  patternRules: [],
  discovered: 3,
  candidates: [
    candidate("ZETA", 85, ["momentum-breakout"]),
    candidate("ACME", 78, ["momentum-breakout"]),
    candidate("OMEGA", 70, ["pullback-continuation"]),
  ],
};

describe("stock detail helpers", () => {
  it("splits the discovery score over its factors", () => {
    const rows = factorRows(OVERVIEW);
    // Weighted average: (80 x 0.5 + 76 x 0.5) / 1 = 78, the discovery score.
    expect(rows.map((r) => [r.name, r.weightPct, r.contribution])).toEqual([
      ["Momentum 20d", 50, 40],
      ["Volume expansion", 50, 38],
    ]);
    expect(rows.reduce((s, r) => s + r.contribution, 0)).toBe(OVERVIEW.discovery?.score);
  });

  it("derives plan levels, risks, changes, rank and similar shares", () => {
    expect(bestPlan(OVERVIEW)?.strategy).toBe("relative-strength@1.1.0");
    expect(planLevels(PLAN)).toEqual({ downside: 0.05, upside: 0.1, rewardRisk: 2 });
    expect(riskFactors(OVERVIEW)).toEqual([
      "Momentum Breakout: breakout volume against the 20-session average (>= 1.5)",
    ]);
    expect(todaysChanges(OVERVIEW).map((c) => c.text)).toEqual([
      "Closed up 2.56% at ₹200.00",
      "Volume 1.80x the 20-day average",
      "Momentum breakout pattern detected",
      "Strategy alignment 2/3",
    ]);
    expect(discoveryRank(DISCOVERY, "ACME")).toBe(2);
    expect(discoveryRank(DISCOVERY, "NONE")).toBeNull();
    expect(sessionChange(OVERVIEW)?.abs).toBe(5);
    expect(similar(DISCOVERY, OVERVIEW).map((c) => c.symbol)).toEqual(["ZETA"]);
  });
});

describe("V2 stock detail", () => {
  it("shows the backend overview with no made-up data", async () => {
    server.use(
      http.get("*/api/v1/market/stocks/ACME/overview", () => HttpResponse.json(OVERVIEW)),
      http.get("*/dev/discovery", () => HttpResponse.json(DISCOVERY)),
      http.get("*/api/v1/market/stocks/:symbol/candles", () => HttpResponse.json([])),
      http.get("*/api/v1/opportunities/intraday", () => HttpResponse.json([])),
    );
    renderApp("/v2/stocks/ACME");

    expect(await screen.findByRole("heading", { name: "ACME" })).toBeInTheDocument();
    expect(await screen.findByText("₹200.00")).toBeInTheDocument();
    expect(screen.getByText(/\+5\.00 \(\+2\.56%\)/)).toBeInTheDocument();

    expect(screen.getByText(/In NIFTY 500/)).toBeInTheDocument();

    const scores = screen.getByRole("region", { name: "Rank and scores" });
    expect(await within(scores).findByText("#2")).toBeInTheDocument();
    expect(within(scores).getByText(/of 3 discovered/)).toBeInTheDocument();
    expect(within(scores).getByText("40")).toBeInTheDocument();
    expect(screen.getByRole("region", { name: "Market regime alignment" })).toHaveTextContent("Bullish");
    expect(await screen.findByText("Sector not available")).toBeInTheDocument();
    expect(screen.getByRole("region", { name: "Why is ACME Ranked #2?" })).toHaveTextContent("Momentum 20d");
    expect(screen.getByRole("region", { name: "Strategy Agreement" })).toHaveTextContent("2 / 3");

    const risk = screen.getByRole("region", { name: "Opportunity Risk Analysis" });
    expect(within(risk).getByText("1 : 2.0")).toBeInTheDocument();
    expect(within(risk).getByText("10.00%")).toBeInTheDocument();
    expect(within(risk).getByText("5.00%")).toBeInTheDocument();

    const similarPanel = screen.getByRole("region", { name: "Similar Opportunities" });
    expect(within(similarPanel).getByText("ZETA")).toBeInTheDocument();
    expect(screen.getByRole("tab", { name: "Fundamentals" })).toBeEnabled();
    expect(await screen.findByRole("button", { name: /Add to watchlist/ })).toBeInTheDocument();
    expect(screen.getByText("No stored end-of-day candles in this range.")).toBeInTheDocument();
  });

  it("lists strategy conditions on the signals tab", async () => {
    const user = userEvent.setup();
    server.use(
      http.get("*/api/v1/market/stocks/ACME/overview", () => HttpResponse.json(OVERVIEW)),
      http.get("*/dev/discovery", () => HttpResponse.json(DISCOVERY)),
      http.get("*/api/v1/market/stocks/:symbol/candles", () => HttpResponse.json([])),
      http.get("*/api/v1/opportunities/intraday", () => HttpResponse.json([])),
    );
    renderApp("/v2/stocks/ACME");

    await user.click(await screen.findByRole("tab", { name: "Strategy Signals" }));
    const rs = screen.getByRole("region", { name: "Relative Strength" });
    expect(within(rs).getByText("Beats NIFTY")).toBeInTheDocument();
    expect(within(rs).getByText("PASS")).toBeInTheDocument();
  });

  it("shows stored percentages when the detail endpoint is disabled", async () => {
    server.use(
      http.get("*/api/v1/market/stocks/DEMO/overview", () =>
        HttpResponse.json(
          { status: 404, detail: "No static resource dev/stocks/DEMO/overview." },
          { status: 404 },
        ),
      ),
      http.get("*/api/v1/market/stock-matrix", () =>
        HttpResponse.json([
          {
            isin: "demo",
            symbol: "DEMO",
            name: "Sample",
            instrumentId: 1,
            membershipDate: "2026-12-01",
            asOf: "2026-12-15",
            source: "Stored",
            discoveryScore: 80,
            return20d: 0.2586,
            return60d: null,
            relativeStrength60d: -0.02,
            volumeRatio20d: 1,
            rsi14: null,
            patternsJson: "[]",
          },
        ]),
      ),
    );
    renderApp("/v2/stocks/DEMO");
    expect(await screen.findByText("+25.86%")).toBeInTheDocument();
    expect(screen.getByText("-2.00%")).toBeInTheDocument();
  });
  it("explains a backend refusal", async () => {
    server.use(
      http.get("*/api/v1/market/stocks/NOPE/overview", () =>
        HttpResponse.json({ status: 404, detail: "no active share with candles for NOPE" }, { status: 404 }),
      ),
    );
    renderApp("/v2/stocks/NOPE");

    expect(await screen.findByRole("alert")).toHaveTextContent("Could not load NOPE");
  });

  const company = {
    readAt: "2026-12-24T05:00:00Z",
    about: "Makes cookers.",
    sector: "Household Goods",
    marketCapCrore: 1228.48,
    ratios: [{ name: "P/E", company: "25.89", sector: "7.39" }],
    statementType: "consolidated",
    income: [
      {
        category: "revenue",
        points: [
          { period: "Mar 2026", value: 110 },
          { period: "Mar 2025", value: 100 },
          { period: "Mar 2006", value: 10 },
        ],
      },
    ],
    balance: [],
    cashFlow: [],
    holdings: [{ category: "promoters", points: [{ period: "Nov 2026", value: 46.73 }] }],
    actions: [],
    missing: ["cash-flow"],
  };
  const link = "https://example.com/a.pdf";
  const omega = {
    forecastSession: "2026-12-24",
    forecast: null,
    listSession: "2026-12-24",
    morningAt: "2026-12-24T03:20:00Z",
    morning: { place: 3, rank: 12, headline: "Bags an order", source: "NSE", reason: "its own filing" },
    liveAt: "2026-12-24T04:20:00Z",
    live: null,
    removed: "it fell sharply: 5.0% down",
    stories: [
      { at: "2026-12-24T04:00:00Z", headline: "x", link, source: "NSE", reason: "filing", effect: "good" },
    ],
  };
  const stock = "*/api/v1/market/stocks/ACME";
  const pages = () => {
    server.use(
      http.get(`${stock}/overview`, () => HttpResponse.json(OVERVIEW)),
      http.get(`${stock}/candles`, () => HttpResponse.json([])),
      http.get(`${stock}/company`, () => HttpResponse.json(company)),
      http.get(`${stock}/ranks`, () => HttpResponse.json([{ session: "2026-12-01", rank: 41, score: 77 }])),
      http.get(`${stock}/filings`, () =>
        HttpResponse.json([
          {
            at: "2026-12-24T04:00:00Z",
            source: "NSE Corporate Announcements",
            title: "ACME",
            text: "Acme Limited has informed the Exchange regarding a press release: new plant |SUBJECT: Press Release",
            link,
          },
        ]),
      ),
      http.get(`${stock}/peers`, () =>
        HttpResponse.json(
          ["ACME", "RIVAL", "STALE"].map((symbol, i) => ({
            symbol,
            name: symbol,
            self: i === 0,
            marketCapCrore: 100,
            asOf: symbol === "STALE" ? "2026-11-01" : "2026-12-01",
            close: 200 + i,
            day: 0.01,
            days20: -0.02,
            days60: null,
            ratios: { "P/E": "9.1" },
          })),
        ),
      ),
      http.get(`${stock}/options`, () =>
        HttpResponse.json({
          readAt: "2026-12-24T05:00:00Z",
          expiries: [],
          expiry: null,
          lotSize: null,
          spot: null,
          callOpenInterest: null,
          putOpenInterest: null,
          strikes: [],
        }),
      ),
      http.get("*/api/v1/owner/stocks/ACME/omega", () => HttpResponse.json(omega)),
      http.get("*/dev/discovery", () =>
        HttpResponse.json({ status: 404, detail: "No static resource dev/discovery." }, { status: 404 }),
      ),
      http.get("*/api/v1/opportunities/intraday", () => HttpResponse.json([])),
    );
  };

  it("opens every tab with what was really received", async () => {
    const user = userEvent.setup();
    pages();
    renderApp("/v2/stocks/ACME");
    const open = async (name: string) => {
      await user.click(await screen.findByRole("tab", { name }));
    };

    expect(await screen.findAllByText("#41")).not.toHaveLength(0);
    expect(await screen.findByText("Household Goods")).toBeInTheDocument();
    expect(screen.queryByRole("region", { name: "Aura AI" })).not.toBeInTheDocument();
    for (const t of screen.getAllByRole("tab")) expect(t).toBeEnabled();

    await open("Intelligence");
    expect(await screen.findByText("Removed: it fell sharply: 5.0% down")).toBeInTheDocument();
    expect(screen.getByText("Yes, place 3")).toBeInTheDocument();

    await open("Fundamentals");
    const sales = await screen.findByRole("region", { name: "Sales and profit" });
    expect(within(sales).getByText("+10.00%")).toBeInTheDocument();
    expect(within(sales).queryByText("Mar 2006")).not.toBeInTheDocument();
    expect(screen.getByText("Upstox did not answer for this part.")).toBeInTheDocument();
    expect(screen.getByText("46.73")).toBeInTheDocument();

    await open("News & Events");
    const story = await screen.findByRole("link", { name: "A press release: new plant" });
    expect(story).toHaveAttribute("href", link);
    expect(await screen.findByText("▲ Positive")).toBeInTheDocument();
    expect(screen.queryByText("x")).not.toBeInTheDocument();

    await open("Peer Comparison");
    const stale = (await screen.findByRole("link", { name: "STALE" })).closest("tr");
    expect(stale).not.toHaveTextContent("+1.00%");
    expect(screen.getByRole("link", { name: "RIVAL" }).closest("tr")).toHaveTextContent("+1.00%");

    await open("Options View");
    expect(await screen.findByText(/ACME has no options/)).toBeInTheDocument();
  });

  it("keeps the other tabs when a share has no stored prices, and says when a source fails", async () => {
    const user = userEvent.setup();
    pages();
    server.use(
      http.get(`${stock}/overview`, () =>
        HttpResponse.json({ status: 404, detail: "no prices" }, { status: 404 }),
      ),
      http.get(`${stock}/peers`, () =>
        HttpResponse.json({ status: 502, detail: "Upstox did not answer" }, { status: 502 }),
      ),
    );
    renderApp("/v2/stocks/ACME");
    expect(await screen.findByRole("alert")).toHaveTextContent("Could not load ACME");
    await user.click(screen.getByRole("tab", { name: "Peer Comparison" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("Could not load similar companies");
    await user.click(screen.getByRole("tab", { name: "Fundamentals" }));
    expect(await screen.findByText("Makes cookers.")).toBeInTheDocument();
  });
});
