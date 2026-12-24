import { http, HttpResponse } from "msw";
import { setupServer } from "msw/node";
import {
  DECIDED,
  PAPER_ACCOUNT,
  PAPER_TRADES,
  PAPER_VIEW,
  PORTFOLIO,
  PROPOSED,
  RUNS,
  SCREENS,
  SERIES,
  SHARE,
  SHORTLIST,
  SPEND,
  SWEEP,
} from "./fixtures";

/** A fake backend for component tests (like WireMock). Tests override handlers with server.use(). */
export const handlers = [
  http.get("*/actuator/health", () => HttpResponse.json({ status: "UP" })),
  // Signed in as the owner by default (ADR 0079); auth tests override these.
  http.get("*/api/v1/auth/me", () =>
    HttpResponse.json({
      id: 1,
      username: "owner",
      displayName: "Owner",
      role: "OWNER",
      mustChangePassword: false,
    }),
  ),
  http.get("*/api/v1/notifications", () => HttpResponse.json({ unread: 0, items: [] })),
  http.get("*/api/v1/market/overview", () =>
    HttpResponse.json({
      session: "2026-12-02",
      market: "UNKNOWN",
      computedAt: "2026-12-02T16:00:00Z",
      source: "SYNTHETIC_TEST_FIXTURE",
      indices: [],
      volatility: null,
      breadth: null,
      sectors: [],
      regime: {
        label: "UNKNOWN",
        evidence: "No market data in this test.",
        conditions: [],
        met: 0,
        known: 0,
        total: 0,
      },
      story: { headline: "", body: "", tags: [] },
      caveats: ["Synthetic test fixture; no market data."],
    }),
  ),
  http.get("*/api/v1/opportunities/intraday/:id/context", ({ params }) => {
    const emptyContext = (type: "SECTOR" | "INSTITUTIONAL" | "FUNDAMENTAL" | "NEWS_EVENT") => ({
      type,
      subjectKey: "SYNTHETIC_TEST_FIXTURE",
      decisionAt: "2026-12-02T04:05:00Z",
      availability: "UNAVAILABLE",
      evidence: [],
      unavailableReason: "No context data in this test.",
    });
    return HttpResponse.json({
      opportunityId: Number(params.id),
      symbol: "ACME",
      decisionTime: "2026-12-02T04:05:00Z",
      sector: emptyContext("SECTOR"),
      institutional: emptyContext("INSTITUTIONAL"),
      fundamental: emptyContext("FUNDAMENTAL"),
      news: emptyContext("NEWS_EVENT"),
      marketRegime: {
        status: "UNKNOWN",
        regime: null,
        score: null,
        evidence: "No regime data in this test.",
        source: null,
        asOf: "2026-12-02",
      },
    });
  }),
  http.get("*/api/v1/paper/accounts/:id/autonomy", () =>
    HttpResponse.json({ platformEnabled: false, accountEnabled: false, autonomous: false }),
  ),
  http.get("*/api/v1/owner/users", () => HttpResponse.json([])),
  http.get("*/api/v1/owner/audit", () => HttpResponse.json([])),
  http.get("*/api/v1/paper/accounts/:id/history", () => HttpResponse.json([])),
  http.get("*/api/v1/paper/accounts/:id/settings", () =>
    HttpResponse.json({ currentVersion: 0, versions: [], screens: [] }),
  ),
  http.get("*/api/v1/auth/csrf", () =>
    HttpResponse.json(
      { headerName: "X-XSRF-TOKEN", cookieName: "XSRF-TOKEN" },
      { headers: { "Set-Cookie": "XSRF-TOKEN=test-token; Path=/" } },
    ),
  ),
  http.get("*/dev/jobs/runs", () => HttpResponse.json(RUNS)),
  http.get("*/dev/llm/spend", () => HttpResponse.json(SPEND)),
  http.get("*/dev/marketdata/instruments/series", () => HttpResponse.json(SERIES)),
  http.get("*/dev/marketdata/resolve", ({ request }) => {
    const name = new URL(request.url).searchParams.get("name") ?? "";
    if (/acme cookers/i.test(name)) return HttpResponse.json({ share: SHARE, kind: "NAME", score: 1.0 });
    if (/acme/i.test(name)) {
      return HttpResponse.json({
        candidates: [
          SHARE,
          { ...SHARE, instrumentId: 8, tradingSymbol: "ACMEFIN", name: "Acme Finance Limited" },
        ],
      });
    }
    return HttpResponse.json({ reason: `no NSE share matches '${name}'` });
  }),
  ...["filings", "ranks", "company"].map((part) =>
    http.get(`*/api/v1/market/stocks/:symbol/${part}`, () =>
      part === "company"
        ? HttpResponse.json({ status: 502, detail: "not in this test" }, { status: 502 })
        : HttpResponse.json([]),
    ),
  ),
  http.get("*/api/v1/owner/stocks/:symbol/omega", () =>
    HttpResponse.json({ status: 403, detail: "owner only" }, { status: 403 }),
  ),
  http.get("*/api/v1/market/stocks/:symbol/candles", ({ request, params }) =>
    params.symbol === "ACME" && new URL(request.url).searchParams.get("from") === "2026-11-26"
      ? HttpResponse.json([
          { ts: "2026-11-25T18:30:00Z", open: 440, high: 455, low: 438, close: 450, volume: 1000 },
        ])
      : HttpResponse.json([]),
  ),
  http.get("*/dev/strategies/:id/lifecycle", () => HttpResponse.json([])),
  http.post("*/dev/strategies/:id/approve", () =>
    HttpResponse.json({
      id: "a2c4d76f-6ff9-4ee2-bf7b-ca22e5891b3d",
      strategyId: "momentum-breakout",
      strategyRef: "momentum-breakout@1.1.0",
      validationJobId: "a2c4d76f-6ff9-4ee2-bf7b-ca22e5891b3d",
      status: "APPROVED",
      approvedBy: "Test Reviewer",
      approvalNote: "Approved in test",
      approvedAt: "2026-11-30T12:00:00Z",
      deployedBy: null,
      deploymentNote: null,
      deployedAt: null,
      updatedAt: "2026-11-30T12:00:00Z",
    }),
  ),
  http.post("*/dev/strategies/lifecycle/:id/paper-deploy", () =>
    HttpResponse.json({
      id: "a2c4d76f-6ff9-4ee2-bf7b-ca22e5891b3d",
      strategyId: "momentum-breakout",
      strategyRef: "momentum-breakout@1.1.0",
      validationJobId: "a2c4d76f-6ff9-4ee2-bf7b-ca22e5891b3d",
      status: "PAPER_TRADING",
      approvedBy: "Test Reviewer",
      approvalNote: "Approved in test",
      approvedAt: "2026-11-30T12:00:00Z",
      deployedBy: "Test Reviewer",
      deploymentNote: "Paper test",
      deployedAt: "2026-11-30T12:01:00Z",
      updatedAt: "2026-11-30T12:01:00Z",
    }),
  ),
  http.get("*/dev/screener/screens", () => HttpResponse.json(SCREENS)),
  http.post("*/api/v1/owner/omega-link/live-news/shown", () => HttpResponse.json({ added: 0 })),
  http.get("*/api/v1/owner/omega-link/live-news", () =>
    HttpResponse.json({ asOf: "2026-12-02T06:00:00Z", receivedAt: null, stories: [] }),
  ),
  http.get("*/api/v1/owner/omega-link/status", () =>
    HttpResponse.json({
      enabled: false,
      fixtureAccountId: null,
      lastAllowedSession: null,
      sent: { pending: 0, settled: 0, dead: 0 },
      received: { pending: 0, settled: 0, dead: 0 },
      lastSentAt: null,
      lastReceivedAt: null,
      reconciliation: null,
      limits: [],
    }),
  ),
  // Synthetic symbols only (CLAUDE.md: fixtures are synthetic).
  http.get("*/api/v1/market/screen-vs-radar", ({ request }) =>
    HttpResponse.json({
      session: "2026-12-01",
      screen: new URL(request.url).searchParams.get("screen") ?? "relative-strength-leaders",
      screenDescription: "Synthetic screen",
      radarQualified: 40,
      overlap: 1,
      screenPicks: [
        {
          rank: 1,
          symbol: "ACME",
          name: "Acme Ltd",
          score: 2.1,
          reason: "beat Nifty by 210%",
          radarRank: 2,
          radarScore: 95.5,
          radarTags: ["pullback-continuation"],
        },
        {
          rank: 2,
          symbol: "OMEGA",
          name: "Omega Ltd",
          score: 1.4,
          reason: "beat Nifty by 140%",
          radarRank: null,
          radarScore: null,
          radarTags: [],
        },
      ],
      radarTop: [
        {
          rank: 1,
          symbol: "ZETA",
          name: "Zeta Ltd",
          score: 100,
          tags: ["momentum-breakout"],
          screenRank: null,
        },
        {
          rank: 2,
          symbol: "ACME",
          name: "Acme Ltd",
          score: 95.5,
          tags: ["pullback-continuation"],
          screenRank: 1,
        },
      ],
    }),
  ),
  http.get("*/dev/screener/movers", () =>
    HttpResponse.json({
      asOf: "2026-11-27",
      source: "UPSTOX",
      evaluated: 0,
      skipped: {},
      medianVolatilityPct: null,
      basis: "Ranked by 20-day volatility.",
      movers: [],
    }),
  ),
  http.get("*/dev/screener/:name", ({ params }) =>
    HttpResponse.json({ ...SHORTLIST, screen: String(params.name) }),
  ),
  http.get("*/dev/backtest/portfolio", () => HttpResponse.json(PORTFOLIO)),
  http.get("*/dev/backtest/sweep", () => HttpResponse.json(SWEEP)),
  http.get("*/api/v1/paper/accounts", () => HttpResponse.json([PAPER_ACCOUNT])),
  http.get("*/api/v1/paper/accounts/:id", () => HttpResponse.json(PAPER_VIEW)),
  http.get("*/api/v1/paper/accounts/:id/orders", () => HttpResponse.json([...PROPOSED, ...DECIDED])),
  http.get("*/api/v1/paper/accounts/:id/suggestions", ({ params }) =>
    HttpResponse.json({
      accountId: Number(params.id),
      asOf: "2026-12-02T06:00:00Z",
      newsReceivedAt: null,
      suggestions: [],
    }),
  ),
  http.get("*/api/v1/paper/accounts/:id/trades", () => HttpResponse.json(PAPER_TRADES)),
  http.get("*/api/v1/paper/accounts/:id/signal-snapshots", () => HttpResponse.json([])),
  http.get("*/api/v1/paper/accounts/:id/watchlist", ({ params }) =>
    HttpResponse.json({
      accountId: Number(params.id),
      accountName: PAPER_ACCOUNT.name,
      source: "UPSTOX",
      session: null,
      count: 0,
      maxItems: 200,
      asOf: "2026-12-03T05:00:00Z",
      items: [],
    }),
  ),
  http.get("*/api/v1/paper/accounts/:id/watchlist", ({ params }) =>
    HttpResponse.json({
      accountId: Number(params.id),
      accountName: "rs-paper",
      source: "UPSTOX",
      session: "2026-12-02",
      count: 0,
      maxItems: 200,
      asOf: "2026-12-03T05:00:00Z",
      items: [],
    }),
  ),
];

export const server = setupServer(...handlers);
