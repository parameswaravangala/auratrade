import { describe, expect, it } from "vitest";
import { parseGateReport } from "./strategy-validation-report";

const report = {
  strategy: "momentum-breakout",
  passed: true,
  from: "2024-01-01",
  oosStart: "2024-07-01",
  to: "2025-01-01",
  source: "test-fixture",
  benchmark: "NIFTY 50",
  settings: 1,
  candidateShares: 10,
  seconds: 2,
  chosenSetting: "baseline",
  checks: [{ name: "minimum trades", passed: true, value: "20", threshold: "10" }],
  outOfSample: { trades: 20, winRate: 0.6, expectancy: 1.2, profitFactor: 1.8, totalNet: 1200 },
  walkForward: { trades: 15, winRate: 0.55, expectancy: 0.9, profitFactor: 1.4, totalNet: 900 },
  settingsBeatingNifty: 1,
  settingCount: 1,
  defaultMaxDrawdown: 12,
  caveats: [],
};

describe("parseGateReport", () => {
  it("parses a direct gate report", () => {
    expect(parseGateReport(report)).toMatchObject({ strategy: "momentum-breakout", passed: true });
  });

  it("finds a report inside execution result envelopes", () => {
    expect(parseGateReport({ result: { data: report } })).toMatchObject({
      strategy: "momentum-breakout",
      passed: true,
    });
  });

  it("parses a JSON-encoded nested report", () => {
    expect(parseGateReport(JSON.stringify({ report }))).toMatchObject({
      strategy: "momentum-breakout",
      passed: true,
    });
  });

  it("normalizes the actual background job payload with nested report and root metadata", () => {
    const actualJobResult = {
      strategyRef: "momentum-breakout@1.1.0",
      from: "2019-01-01",
      oosStart: "2023-01-01",
      to: "2026-11-27",
      source: "UPSTOX",
      benchmark: "NIFTY",
      settings: 16,
      candidateShares: 897,
      seconds: 8779,
      report: {
        strategyRef: "momentum-breakout@1.1.0",
        passed: false,
        checks: report.checks,
        chosenSettingId: "resistanceLookback=20,minVolumeRatio=1.5,regimeFilter=0,hold=15",
        outOfSample: {
          trades: 482,
          winRate: 0.2634854771784232,
          expectancy: -456.4764310884898,
          profitFactor: 0.7753599923056363,
          totalNet: -220021.6397846521,
        },
        walkForward: {
          trades: 481,
          winRate: 0.2785862785862786,
          expectancy: -483.1669406491512,
          profitFactor: 0.7732931077182124,
          totalNet: -232403.2984522417,
        },
        settingsBeatingNifty: 0,
        settingCount: 16,
        defaultMaxDrawdown: -0.3136101972903081,
      },
      caveats: ["Survivorship bias"],
    };
    expect(parseGateReport(actualJobResult)).toMatchObject({
      strategy: "momentum-breakout@1.1.0",
      passed: false,
      from: "2019-01-01",
      to: "2026-11-27",
      source: "UPSTOX",
      benchmark: "NIFTY",
      settings: 16,
      candidateShares: 897,
      chosenSetting: "resistanceLookback=20,minVolumeRatio=1.5,regimeFilter=0,hold=15",
      outOfSample: { trades: 482, expectancy: -456.4764310884898 },
      walkForward: { trades: 481, expectancy: -483.1669406491512 },
      caveats: ["Survivorship bias"],
    });
  });

  it("preserves Failure Intelligence diagnostics from the background gate envelope", () => {
    const diagnostics = {
      trades: 2,
      winners: 1,
      losers: 1,
      winRate: 0.5,
      totalNet: 100,
      expectancy: 50,
      profitFactor: 2,
      topFiveWinnerSharePct: 100,
      byExitReason: [],
      byHoldingPeriod: [],
      byRsiAtSignal: [],
      byVolumeRatioAtSignal: [],
      byBreakoutExtensionAtSignal: [],
      byMarketRegimeAtSignal: [],
      byInvalidationRule: [],
      exitPolicyCounterfactuals: [
        {
          policy: "ORIGINAL",
          description: "Original plan",
          eligibleSignals: 50,
          closedTrades: 40,
          winners: 12,
          winRate: 0.3,
          totalNet: -1000,
          expectancy: -25,
          profitFactor: 0.8,
          maxDrawdownPct: 22.5,
          oosStartEquity: 1000000,
          finalEquity: 999000,
          averageOpenPositions: 2.1,
          maxOpenPositions: 5,
          positionLimit: 5,
          openAtEnd: 1,
          matchedTrades: 40,
          matchedClosedTrades: 36,
          matchedOpenAtEnd: 4,
          matchedTotalNet: -1200,
          matchedExpectancy: -30,
          matchedProfitFactor: 0.75,
        },
      ],
      allTrades: [],
      worstTrades: [
        {
          symbol: "AAA",
          entryDate: "2025-01-02",
          exitDate: "2025-01-05",
          netPnl: -30,
          exitReason: "INVALIDATED",
          sessionsHeld: 3,
          maePct: -8.5,
          mfePct: 12,
          invalidationRule: "Close below breakout base",
          invalidationObservedDate: "2025-01-04",
          invalidationLevel: 100,
          invalidationClose: 98,
          finalExitPrice: 97,
          postExitReturns: [
            { sessions: 1, date: "2025-01-06", close: 99, returnPct: 2.06, status: "AVAILABLE" },
            { sessions: 3, date: null, close: null, returnPct: null, status: "INSUFFICIENT_HISTORY" },
            { sessions: 5, date: "2025-01-10", close: null, returnPct: null, status: "MISSING_BAR" },
          ],
        },
      ],
      bestTrades: [],
      interpretationLimits: ["Descriptive only"],
    };
    const parsed = parseGateReport({ report, diagnostics });
    expect(parsed?.diagnostics).toEqual(diagnostics);
  });

  it("preserves diagnostics from legacy persisted reports without matched counterfactual fields", () => {
    const legacyDiagnostics = {
      trades: 484,
      winners: 128,
      losers: 356,
      winRate: 128 / 484,
      totalNet: -216827.6593699271,
      expectancy: -447.9910317560477,
      profitFactor: 0.7789531949290874,
      topFiveWinnerSharePct: 11.80291228173329,
      byExitReason: [],
      byHoldingPeriod: [],
      worstTrades: [
        {
          symbol: "ITC",
          entryDate: "2025-01-03",
          exitDate: "2025-01-06",
          netPnl: -11523.47222,
          exitReason: "INVALIDATED",
          sessionsHeld: 1,
          maePct: null,
          mfePct: null,
          invalidationRule: "close back below the breakout level",
          invalidationObservedDate: "2025-01-03",
          invalidationLevel: 486.85,
          invalidationClose: 481.6,
          finalExitPrice: 455.3722,
          postExitReturns: [
            { sessions: 1, date: "2025-01-07", close: 441.1, returnPct: -3.13, status: "AVAILABLE" },
          ],
        },
      ],
      bestTrades: [],
      interpretationLimits: ["Descriptive only"],
      exitPolicyCounterfactuals: [
        {
          policy: "ORIGINAL",
          description: "Original plan",
          eligibleSignals: 2548,
          closedTrades: 484,
          winners: 128,
          winRate: 128 / 484,
          totalNet: -216827.6593699271,
          expectancy: -447.9910317560477,
          profitFactor: 0.7789531949290874,
          maxDrawdownPct: 31.3610197290308,
          oosStartEquity: 864926.1960625789,
          finalEquity: 652513.0687806519,
          averageOpenPositions: 3.617131062951496,
          maxOpenPositions: 5,
          openAtEnd: 3,
        },
      ],
    };

    const parsed = parseGateReport({ ...report, diagnostics: legacyDiagnostics });

    expect(parsed).not.toBeNull();
    expect(parsed?.passed).toBe(true);
    expect(parsed?.diagnostics?.trades).toBe(484);
    expect(parsed?.diagnostics?.worstTrades[0]).toMatchObject({ maePct: null, mfePct: null });
    expect(parsed?.diagnostics?.exitPolicyCounterfactuals[0]).toMatchObject({
      policy: "ORIGINAL",
      closedTrades: 484,
      maxOpenPositions: 5,
    });
  });

  it("does not treat an unknown result as an approved report", () => {
    expect(parseGateReport({ passed: true, note: "not a gate report" })).toBeNull();
  });
});
