/**
 * Response shapes of the backend's dev endpoints, checked at runtime with Zod (like Bean Validation
 * on everything that arrives). Mirrors the Java records named in each comment. When the backend
 * publishes `/api/v1` with OpenAPI, these are generated instead (ADR 0019).
 */
import { z } from "zod";

const isoDate = z.string().regex(/^\d{4}-\d{2}-\d{2}$/, "expected yyyy-MM-dd");
const instant = z.string().refine((s) => !Number.isNaN(Date.parse(s)), "expected an ISO instant");

/** com.auratrade.platform.jobs.JobRunRepository.JobRun */
export const JobRun = z.object({
  id: z.number(),
  jobName: z.string(),
  trigger: z.enum(["SCHEDULE", "STARTUP", "MANUAL"]),
  windowFrom: isoDate.nullable(),
  windowTo: isoDate.nullable(),
  status: z.enum(["RUNNING", "SUCCEEDED", "PARTIAL", "FAILED"]),
  itemsOk: z.number(),
  itemsFailed: z.number(),
  detail: z.string().nullable(),
  startedAt: instant,
  finishedAt: instant.nullable(),
});
export type JobRun = z.infer<typeof JobRun>;
export const JobRuns = z.array(JobRun);

/** com.auratrade.marketdata.BackfillService.Status (GET /dev/marketdata/backfills) */
export const BackfillStatus = z.object({
  id: z.number(),
  source: z.string(),
  interval: z.string(),
  from: isoDate,
  to: isoDate,
  series: z.string(),
  status: z.enum(["PENDING", "DONE", "DONE_WITH_FAILURES", "CANCELLED"]),
  pending: z.number(),
  done: z.number(),
  failed: z.number(),
  candlesStored: z.number(),
  firstFailures: z.array(z.string()),
});
export type BackfillStatus = z.infer<typeof BackfillStatus>;
export const BackfillStatuses = z.array(BackfillStatus);

/** POST /dev/jobs/{name}/run */
export const JobTriggered = z.object({ job: z.string(), result: z.string() });

/** com.auratrade.marketdata.InstrumentRepository.SeriesCount */
export const SeriesCount = z.object({ series: z.string(), active: z.number(), inactive: z.number() });
export type SeriesCount = z.infer<typeof SeriesCount>;
export const SeriesCounts = z.array(SeriesCount);

/** com.auratrade.llmgateway.SpendRow and SpendReport. Money arrives as JSON numbers; display only. */
const SpendRow = z.object({
  agent: z.string(),
  tier: z.string(),
  runs: z.number(),
  tokens: z.number(),
  costUsd: z.number(),
});
export const SpendReport = z.object({
  monthSpendUsd: z.number(),
  budgetUsd: z.number(),
  usedPercent: z.number(),
  month: z.array(SpendRow),
  today: z.array(SpendRow),
});
export type SpendReport = z.infer<typeof SpendReport>;

/** com.auratrade.marketdata.ShareRef */
export const ShareRef = z.object({
  instrumentId: z.number(),
  tradingSymbol: z.string(),
  name: z.string(),
  series: z.string(),
});
export type ShareRef = z.infer<typeof ShareRef>;

export const MatchKind = z.enum(["ALIAS", "SYMBOL", "NAME", "FUZZY"]);
export type MatchKind = z.infer<typeof MatchKind>;

/**
 * com.auratrade.marketdata.Resolution is a sealed interface serialised without a type field, so the
 * three cases are told apart by their fields. `/api/v1` should add a `type` tag (ADR 0019).
 */
export const Resolution = z.union([
  z
    .object({ share: ShareRef, kind: MatchKind, score: z.number() })
    .transform((r) => ({ type: "RESOLVED" as const, ...r })),
  z.object({ candidates: z.array(ShareRef) }).transform((r) => ({ type: "AMBIGUOUS" as const, ...r })),
  z.object({ reason: z.string() }).transform((r) => ({ type: "UNRESOLVED" as const, ...r })),
]);
export type Resolution = z.infer<typeof Resolution>;

/** com.auratrade.marketdata.Candle. Prices arrive as JSON numbers: display only, never computed. */
export const Candle = z.object({
  ts: instant,
  open: z.number(),
  high: z.number(),
  low: z.number(),
  close: z.number(),
  volume: z.number(),
});
export type Candle = z.infer<typeof Candle>;
export const Candles = z.array(Candle);

/** com.auratrade.marketdata.CandleIngestionService.Result */
export const IngestionResult = z.object({
  symbol: z.string(),
  source: z.string(),
  interval: z.string(),
  from: isoDate,
  to: isoDate,
  fetched: z.number(),
  stored: z.number(),
  newestDate: isoDate.nullable(),
  issues: z.array(z.object({ severity: z.string() }).loose()),
});
export type IngestionResult = z.infer<typeof IngestionResult>;

/** com.auratrade.llmgateway.LlmResult. `text` is untrusted model output: render as text only. */
export const LlmResult = z.object({
  text: z.string(),
  tier: z.string(),
  model: z.string(),
  usage: z.object({ inputTokens: z.number(), outputTokens: z.number() }).loose(),
  costUsd: z.number(),
  runId: z.string().nullable(),
});
export type LlmResult = z.infer<typeof LlmResult>;

/** Spring Boot actuator health (details hidden by configuration). */
export const Health = z.object({ status: z.string() });

/** RFC 9457 problem detail, which the backend returns for handled errors. */
export const ProblemDetail = z
  .object({ title: z.string().optional(), detail: z.string().optional(), status: z.number().optional() })
  .loose();

// ---- Screener and backtests (Playbook lab). BigDecimal arrives as JSON numbers; display only. ----

/** A BigDecimal the backend may leave null (for example a win rate with no trades). */
const dec = z.number().nullable();
/** Java Map<Integer, BigDecimal> arrives with string keys, for example {"2024": 12.3}. */
const byYear = z.record(z.string().regex(/^\d{4}$/), z.number());

/** com.auratrade.screener.ScreenerService.ScreenInfo */
export const ScreenInfo = z.object({ name: z.string(), description: z.string(), lookback: z.number() });
export type ScreenInfo = z.infer<typeof ScreenInfo>;
export const ScreenInfos = z.array(ScreenInfo);

/** com.auratrade.screener.Screen.Hit */
export const ScreenHit = z.object({
  symbol: z.string(),
  name: z.string(),
  score: z.number(),
  metrics: z.record(z.string(), z.number()),
  reason: z.string(),
});
export type ScreenHit = z.infer<typeof ScreenHit>;

/** com.auratrade.screener.ScreenerService.Result */
export const ScreenResult = z.object({
  screen: z.string(),
  description: z.string(),
  asOf: isoDate,
  source: z.string(),
  evaluated: z.number(),
  matched: z.number(),
  skipped: z.record(z.string(), z.number()),
  shortlist: z.array(ScreenHit),
});
export type ScreenResult = z.infer<typeof ScreenResult>;

/** com.auratrade.backtest.PortfolioSimulationService.Request (echoed back in the report) */
export const PortfolioRequest = z.object({
  screen: z.string(),
  from: isoDate,
  to: isoDate,
  initialCapital: z.number(),
  maxPositions: z.number(),
  riskPerTradePct: z.number(),
  maxPositionPct: z.number(),
  atrMultiple: z.number(),
  maxHoldSessions: z.number(),
  slippageBps: z.number(),
  costs: z.boolean(),
  regimeFilter: z.boolean(),
});

/** com.auratrade.backtest.PortfolioSimulator.Trade */
export const Trade = z.object({
  symbol: z.string(),
  entryDate: isoDate,
  entryPrice: z.number(),
  quantity: z.number(),
  exitDate: isoDate,
  exitPrice: z.number(),
  exitReason: z.string(),
  sessionsHeld: z.number(),
  costs: z.number(),
  netPnl: z.number(),
});
export type Trade = z.infer<typeof Trade>;

/** com.auratrade.backtest.PortfolioSimulator.Day. `benchmark` is Nifty scaled to the starting capital. */
export const EquityDay = z.object({
  date: isoDate,
  equity: z.number(),
  cash: z.number(),
  positions: z.number(),
  benchmark: dec,
});
export type EquityDay = z.infer<typeof EquityDay>;

/** com.auratrade.backtest.PortfolioMetrics.Summary. Percentages are already ×100; drawdowns negative. */
export const PortfolioSummary = z.object({
  startEquity: z.number(),
  endEquity: z.number(),
  totalReturnPct: dec,
  cagrPct: dec,
  maxDrawdownPct: dec,
  annualVolatilityPct: dec,
  sharpe: dec,
  benchmarkTotalReturnPct: dec,
  benchmarkCagrPct: dec,
  benchmarkMaxDrawdownPct: dec,
  trades: z.number(),
  winRatePct: dec,
  avgWinPct: dec,
  avgLossPct: dec,
  profitFactor: dec,
  avgSessionsHeld: dec,
  avgPositions: dec,
  totalCosts: dec,
  exitsByReason: z.record(z.string(), z.number()),
  returnPctByYear: byYear,
  benchmarkReturnPctByYear: byYear,
});
export type PortfolioSummary = z.infer<typeof PortfolioSummary>;

/** com.auratrade.backtest.PortfolioSimulationService.Report */
export const PortfolioReport = z.object({
  request: PortfolioRequest,
  source: z.string(),
  benchmark: z.string(),
  signalDays: z.number(),
  candidateShares: z.number(),
  seconds: z.number(),
  summary: PortfolioSummary,
  worstTrades: z.array(Trade),
  bestTrades: z.array(Trade),
  equityCurveWeekly: z.array(EquityDay),
  caveats: z.array(z.string()),
});
export type PortfolioReport = z.infer<typeof PortfolioReport>;

/** com.auratrade.backtest.StrategySweepService.Window */
export const SweepWindow = z.object({
  cagrPct: dec,
  maxDrawdownPct: dec,
  sharpe: dec,
  trades: z.number(),
  benchmarkCagrPct: dec,
  benchmarkMaxDrawdownPct: dec,
});
export type SweepWindow = z.infer<typeof SweepWindow>;

/** com.auratrade.backtest.StrategySweepService.Row */
export const SweepRow = z.object({
  atrMultiple: z.number(),
  maxHold: z.number(),
  regimeFilter: z.boolean(),
  inSample: SweepWindow,
  outOfSample: SweepWindow,
});
export type SweepRow = z.infer<typeof SweepRow>;

/** com.auratrade.backtest.StrategySweepService.Report */
export const SweepReport = z.object({
  screen: z.string(),
  from: isoDate,
  split: isoDate,
  to: isoDate,
  fixedSettings: z.string(),
  chosen: SweepRow,
  combinations: z.number(),
  combinationsBeatingBenchmarkOutOfSample: z.number(),
  seconds: z.number(),
  rowsByInSampleSharpe: z.array(SweepRow),
  caveats: z.array(z.string()),
});
export type SweepReport = z.infer<typeof SweepReport>;

// ---- Paper trading (ADR 0024), /api/v1/paper. Money arrives as JSON numbers; display only. ----

/** ADR 0079 slice 4. Older responses without a status read as ACTIVE. */
export const AccountStatus = z.enum(["ACTIVE", "PAUSED", "CLOSING", "CLOSED"]);
export type AccountStatus = z.infer<typeof AccountStatus>;

/** com.auratrade.paperbroker.PaperRepository.Account. riskPerTrade and maxPosition are fractions. */
export const PaperAccount = z.object({
  id: z.number(),
  name: z.string(),
  screen: z.string(),
  initialCapital: z.number(),
  cash: z.number(),
  maxPositions: z.number(),
  riskPerTrade: z.number(),
  maxPosition: z.number(),
  atrMultiple: z.number(),
  maxHoldSessions: z.number(),
  regimeFilter: z.boolean(),
  slippageBps: z.number(),
  goLiveCriteria: z.string().nullable(),
  startedOn: isoDate,
  active: z.boolean(),
  status: AccountStatus.default("ACTIVE"),
});
export type PaperAccount = z.infer<typeof PaperAccount>;

export const PaperAccounts = z.array(PaperAccount);

export const ORDER_STATUSES = ["PROPOSED", "APPROVED", "REJECTED", "EXPIRED", "FILLED", "UNFILLED"] as const;

/** com.auratrade.paperbroker.PaperRepository.Order */
export const PaperOrder = z.object({
  id: z.number(),
  accountId: z.number(),
  instrumentId: z.number(),
  symbol: z.string(),
  side: z.enum(["BUY", "SELL"]),
  quantity: z.number(),
  reason: z.string(),
  signalDate: isoDate.optional(),
  fillDate: isoDate,
  stopPrice: dec,
  score: dec,
  detail: z.string().nullable(),
  status: z.enum(ORDER_STATUSES),
  decidedAt: instant.nullable(),
  decidedBy: z.string().nullable(),
  fillPrice: dec,
  fillCosts: dec,
  statusNote: z.string().nullable(),
  /** The signal-day close the order was sized from; the fill is at the next open, so it differs. */
  referencePrice: dec,
  /** Set when the person approved fewer shares than proposed; traded = approvedQuantity ?? quantity. */
  approvedQuantity: z.number().nullable(),
  /** BUY: highest acceptable fill; SELL: lowest. Beyond it the order is UNFILLED. */
  limitPrice: dec,
  /** 09:15 IST on the fill date; decisions after it are refused. */
  decideBy: instant,
  sessionLimit: z.boolean().optional(),
  filledAt: instant.nullish(),
  fillBasis: z
    .enum([
      "SESSION_OPEN_SNAPSHOT",
      "LIVE_LIMIT_TRADE",
      "STRATEGY_ENTRY_OPEN",
      "STRATEGY_ENTRY_TRADE",
      "STRATEGY_STOP",
      "STRATEGY_STOP_GAP",
      "STRATEGY_TARGET",
      "STRATEGY_TARGET_GAP",
      "STRATEGY_INVALIDATED",
    ])
    .nullish(),
});
export type PaperOrder = z.infer<typeof PaperOrder>;
export const PaperOrders = z.array(PaperOrder);

/** One result of POST /api/v1/paper/orders/decide. */
export const DecideOutcome = z.object({
  orderId: z.number(),
  ok: z.boolean(),
  order: PaperOrder.nullable(),
  error: z.string().nullable(),
});
export type DecideOutcome = z.infer<typeof DecideOutcome>;
export const DecideOutcomes = z.array(DecideOutcome);

/** com.auratrade.paperbroker.PaperRepository.Position */
export const PaperPosition = z.object({
  accountId: z.number(),
  instrumentId: z.number(),
  symbol: z.string(),
  quantity: z.number(),
  entryPrice: z.number(),
  entryDate: isoDate,
  entryCosts: z.number(),
  stopPrice: z.number(),
  sessionsHeld: z.number(),
});
export type PaperPosition = z.infer<typeof PaperPosition>;

/** com.auratrade.paperbroker.PaperRepository.EquityPoint, recorded at each session's close. */
export const PaperEquityPoint = z.object({
  date: isoDate,
  cash: z.number(),
  equity: z.number(),
  positions: z.number(),
});
export type PaperEquityPoint = z.infer<typeof PaperEquityPoint>;

/** PaperTradingController.AccountView */
export const PaperAccountView = z.object({
  account: PaperAccount,
  positions: z.array(PaperPosition),
  proposed: z.array(PaperOrder),
  equity: z.array(PaperEquityPoint),
});
export type PaperAccountView = z.infer<typeof PaperAccountView>;

/** Read-only live mark-to-market view. Totals are null unless every holding has a fresh tick. */
export const PaperLiveValuation = z.object({
  accountId: z.number(),
  status: z.enum(["NO_POSITIONS", "LIVE", "PARTIAL", "UNAVAILABLE"]),
  asOf: instant,
  positions: z.number().int(),
  freshQuotes: z.number().int(),
  investedValue: z.number(),
  marketValue: z.number().nullable(),
  unrealisedPnl: z.number().nullable(),
  holdings: z.array(
    z.object({
      instrumentId: z.number(),
      symbol: z.string(),
      quantity: z.number(),
      entryPrice: z.number(),
      investedValue: z.number(),
      stopPrice: z.number(),
      entryDate: isoDate,
      sessionsHeld: z.number().int(),
      lastPrice: z.number().nullable(),
      marketValue: z.number().nullable(),
      unrealisedPnl: z.number().nullable(),
      returnPct: z.number().nullable(),
      exchangeTime: instant.nullable(),
      receivedAt: instant.nullable(),
      quoteAgeMs: z.number().int().nullable(),
      cumulativeVolume: z.number().nullable(),
      freshness: z.enum(["LIVE", "STALE", "UNAVAILABLE"]),
      markPrice: dec.optional(),
      markBasis: z.enum(["LIVE", "LAST_CLOSE", "CORPORATE_ACTION_REVIEW", "UNAVAILABLE"]).optional(),
      markSession: isoDate.nullish(),
      currentValue: dec.optional(),
      dayPnl: dec.optional(),
      dayReturnPct: dec.optional(),
      totalPnl: dec.optional(),
      totalReturnPct: dec.optional(),
      proposedEntryReference: dec.optional(),
      approvedEntryLimit: dec.optional(),
      entryFilledAt: instant.nullish(),
      proposedExitReference: dec.optional(),
      approvedExitLimit: dec.optional(),
      exitStatus: z.enum(["PROPOSED", "APPROVED"]).nullish(),
      strategyTarget: dec.optional(),
    }),
  ),
});
export type PaperLiveValuation = z.infer<typeof PaperLiveValuation>;

/** com.auratrade.paperbroker.HoldingSuggestionService.View */
export const HoldingSuggestions = z.object({
  accountId: z.number(),
  asOf: instant,
  newsReceivedAt: instant.nullable(),
  suggestions: z.array(
    z.object({
      instrumentId: z.number(),
      symbol: z.string(),
      action: z.enum(["ADD", "HOLD", "REDUCE", "EXIT", "REVIEW"]),
      quantity: z.number().int(),
      held: z.number().int(),
      price: z.number().nullable(),
      live: z.boolean(),
      dayChange: z.number().nullable(),
      reason: z.string(),
      headline: z.string().nullable(),
      link: z.string().nullable(),
      source: z.string().nullable(),
      newsAt: instant.nullable(),
    }),
  ),
});
export type HoldingSuggestions = z.infer<typeof HoldingSuggestions>;

/** com.auratrade.paperbroker.PaperRepository.Trade, a closed round trip in the journal. */
export const PaperTrade = z.object({
  id: z.number(),
  symbol: z.string(),
  quantity: z.number(),
  entryDate: isoDate,
  entryPrice: z.number(),
  exitDate: isoDate,
  exitPrice: z.number(),
  exitReason: z.string(),
  sessionsHeld: z.number(),
  costs: z.number(),
  netPnl: z.number(),
  totalReturnPct: dec.optional(),
  exitDayPnl: dec.optional(),
  exitDayReturnPct: dec.optional(),
  proposedEntryReference: dec.optional(),
  approvedEntryLimit: dec.optional(),
  plannedStop: dec.optional(),
  entryFilledAt: instant.nullish(),
  proposedExitReference: dec.optional(),
  approvedExitLimit: dec.optional(),
  exitFilledAt: instant.nullish(),
});
export type PaperTrade = z.infer<typeof PaperTrade>;
export const PaperTrades = z.array(PaperTrade);

/** Immutable point-in-time features captured when a paper BUY proposal is created. */
export const PaperSignalSnapshot = z.object({
  orderId: z.number(),
  instrumentId: z.number(),
  signalDate: isoDate,
  fillDate: isoDate,
  capturedAt: z.string(),
  schemaVersion: z.string(),
  payload: z.string(),
  tradeId: z.number().nullable(),
  linkedAt: z.string().nullable(),
});
export type PaperSignalSnapshot = z.infer<typeof PaperSignalSnapshot>;
export const PaperSignalSnapshots = z.array(PaperSignalSnapshot);

/** com.auratrade.paperbroker.DecisionBrief.Brief (GET /api/v1/paper/accounts/{id}/decision-brief). */
export const DecisionBriefOrder = z.object({
  orderId: z.number(),
  symbol: z.string(),
  side: z.enum(["BUY", "SELL"]),
  reason: z.string(),
  quantity: z.number(),
  referencePrice: dec,
  value: dec,
  estimatedCosts: dec,
  stopPrice: dec,
  riskToStop: dec,
  riskPctOfEquity: dec,
  avgTradedValue: dec,
  /** Order value as a percent of the 20-session average traded value. */
  pctOfTradedValue: dec,
  large: z.boolean(),
  decideBy: instant.nullable(),
  /** PROPOSED waits for a decision; APPROVED is decided and waits to fill. Both count in the totals. */
  status: z.enum(["PROPOSED", "APPROVED"]),
});
export type DecisionBriefOrder = z.infer<typeof DecisionBriefOrder>;

export const DecisionBriefPosition = z.object({
  symbol: z.string(),
  quantity: z.number(),
  entryPrice: z.number(),
  entryDate: isoDate,
  lastClose: dec,
  lastSession: isoDate.nullable(),
  marketValue: z.number(),
  unrealisedPnl: dec,
  stopPrice: z.number(),
  /** How far the last close is above the stop, in percent of the close. */
  distanceToStopPct: dec,
  sessionsHeld: z.number(),
  exitProposed: z.boolean(),
});
export type DecisionBriefPosition = z.infer<typeof DecisionBriefPosition>;

export const DecisionBrief = z.object({
  accountId: z.number(),
  accountName: z.string(),
  dataAsOf: isoDate.nullable(),
  fillDate: isoDate.nullable(),
  decideBy: instant.nullable(),
  cash: z.number(),
  equity: z.number(),
  orders: z.array(DecisionBriefOrder),
  totals: z.object({
    /** Orders already approved and waiting to fill; included in every total. */
    approved: z.number().int(),
    buys: z.number().int(),
    sells: z.number().int(),
    buyValue: z.number(),
    sellValue: z.number(),
    estimatedCosts: z.number(),
    riskAdded: z.number(),
    riskAddedPctOfEquity: dec,
    cashAfter: z.number(),
    investedPctAfter: dec,
    positionsNow: z.number().int(),
    positionsAfter: z.number().int(),
    maxPositions: z.number().int(),
  }),
  positions: z.array(DecisionBriefPosition),
  warnings: z.array(z.object({ code: z.string(), message: z.string() })),
});
export type DecisionBrief = z.infer<typeof DecisionBrief>;

/** com.auratrade.paperbroker.PaperPerformance.Performance (GET /api/v1/paper/accounts/{id}/performance). */
export const CRITERION_STATUSES = ["MET", "IN_PROGRESS", "BEHIND", "NOT_MET", "NOT_MEASURED"] as const;
export const PaperPerformance = z.object({
  accountId: z.number(),
  summary: z.object({
    startedOn: isoDate,
    asOf: isoDate,
    sessions: z.number().int(),
    initialCapital: z.number(),
    equity: z.number(),
    pnl: z.number(),
    returnPct: z.number(),
    niftyReturnPct: dec,
    excessPct: dec,
    maxDrawdownPct: z.number(),
    currentDrawdownPct: z.number(),
  }),
  curve: z.array(
    z.object({
      date: isoDate,
      equity: z.number(),
      accountIndex: z.number(),
      niftyIndex: dec,
      positions: z.number().int(),
    }),
  ),
  trades: z.object({
    closed: z.number().int(),
    wins: z.number().int(),
    losses: z.number().int(),
    winRatePct: dec,
    averageWin: dec,
    averageLoss: dec,
    expectancy: dec,
    profitFactor: dec,
    netPnl: z.number(),
    costs: z.number(),
    averageSessionsHeld: dec,
    byExitReason: z.array(z.object({ reason: z.string(), trades: z.number().int(), netPnl: z.number() })),
  }),
  criteria: z.array(
    z.object({
      id: z.string(),
      title: z.string(),
      target: z.string(),
      current: z.string(),
      progressPct: dec,
      status: z.enum(CRITERION_STATUSES),
    }),
  ),
  eligible: z.boolean(),
  // ADR 0079 slice 5; older responses lack them.
  goLiveFrom: isoDate.optional(),
  versions: z
    .array(
      z.object({
        version: z.number().int(),
        from: isoDate,
        until: isoDate.nullable(),
        reason: z.string(),
        sessions: z.number().int(),
        returnPct: z.number(),
        niftyReturnPct: dec,
        maxDrawdownPct: z.number(),
        closedTrades: z.number().int(),
        netPnl: z.number(),
      }),
    )
    .default([]),
});
export type PaperPerformance = z.infer<typeof PaperPerformance>;

/** com.auratrade.marketdata.DataFreshnessService.Lag: latestSession and sessionsBehind are null when unknown. */
export const FreshnessLag = z.object({
  symbol: z.string(),
  latestSession: isoDate.nullable(),
  sessionsBehind: z.number().int().nullable(),
});
export type FreshnessLag = z.infer<typeof FreshnessLag>;

/** com.auratrade.marketdata.DataFreshnessService.Freshness (GET /api/v1/marketdata/freshness) */
export const Freshness = z.object({
  asOf: instant,
  expectedSession: isoDate.nullable(),
  eodCutoff: z.string(),
  source: z.string(),
  latestSession: isoDate.nullable(),
  sessionsBehind: z.number().int().nullable(),
  shares: z.object({
    total: z.number().int(),
    current: z.number().int(),
    behind: z.record(z.string(), z.number().int()),
    noData: z.number().int(),
    mostBehind: z.array(FreshnessLag),
  }),
  benchmarks: z.array(FreshnessLag),
  otherSources: z.array(z.object({ source: z.string(), latestSession: isoDate.nullable() })),
});
export type Freshness = z.infer<typeof Freshness>;

/** com.auratrade.marketdata.TradingCalendar.NamedDay */
const NamedDay = z.object({ date: isoDate, name: z.string() });

/** com.auratrade.marketdata.CalendarCoverage (GET /api/v1/calendar/coverage) */
export const CalendarCoverage = z.object({
  exchange: z.string(),
  timezone: z.string(),
  coveredYears: z.array(z.number().int()),
  firstDate: isoDate.nullable(),
  lastDate: isoDate.nullable(),
  today: isoDate,
  todayCovered: z.boolean(),
  todayIsTradingDay: z.boolean().nullable(),
  lastClosedSession: isoDate.nullable(),
  nextSession: isoDate.nullable(),
  nextYearCovered: z.boolean(),
  coverageWarning: z.string().nullable(),
  years: z.array(
    z.object({
      year: z.number().int(),
      tradingDays: z.number().int(),
      holidays: z.array(NamedDay),
      specialSessions: z.array(NamedDay),
    }),
  ),
});
export type CalendarCoverage = z.infer<typeof CalendarCoverage>;

/** Broad OHLCV-based opportunity discovery (GET /dev/discovery). */
export const DiscoveryView = z.object({
  asOf: isoDate,
  source: z.string(),
  evaluated: z.number().int(),
  skipped: z.record(z.string(), z.number().int()),
  /** Shares that got a score; `discovered` counts those that also qualify (ADR 0067). */
  scored: z.number().int(),
  minScore: z.number(),
  patternRules: z.array(z.object({ id: z.string(), rule: z.string() })),
  discovered: z.number().int(),
  candidates: z.array(
    z.object({
      instrumentId: z.number().int().positive().optional(),
      symbol: z.string(),
      name: z.string(),
      discoveryScore: z.number(),
      strategyPatterns: z.array(z.string()),
      availableFactors: z.array(
        z.object({
          id: z.string(),
          score: z.number(),
          weight: z.number(),
          evidence: z.string(),
        }),
      ),
      unavailableFactors: z.array(z.string()),
      return20d: z.number().nullable(),
      return60d: z.number().nullable(),
      relativeStrength60d: z.number().nullable(),
      volumeRatio20d: z.number().nullable(),
      rsi14: z.number().nullable(),
      distanceFrom52wHigh: z.number().nullable(),
    }),
  ),
});
export type DiscoveryView = z.infer<typeof DiscoveryView>;

/** com.auratrade.selection.Selection.Result as returned by GET /dev/selection */
const SelectionCondition = z.object({
  id: z.string(),
  description: z.string(),
  required: z.boolean(),
  outcome: z.enum(["PASS", "FAIL", "UNKNOWN"]),
  value: z.number().nullable(),
  threshold: z.string(),
});
const SelectionTarget = z.object({ rMultiple: z.number(), fraction: z.number(), price: z.number() });
const SelectionPlan = z.object({
  entryType: z.enum(["BUY_STOP", "NEXT_OPEN"]),
  trigger: z.number(),
  maxPrice: z.number(),
  validSessions: z.number().int(),
  stop: z.number(),
  stopReason: z.string(),
  riskPerShare: z.number(),
  targets: z.array(SelectionTarget),
  maxHoldSessions: z.number().int(),
});
const SelectionEvaluation = z.object({
  strategy: z.string(),
  status: z.enum(["PASSED", "PARTIAL", "FAILED", "NOT_EVALUATED"]),
  score: z.number(),
  explanation: z.string(),
  conditions: z.array(SelectionCondition),
  plan: SelectionPlan.nullable(),
});
const SelectionCandidate = z.object({
  instrumentId: z.number(),
  symbol: z.string(),
  name: z.string(),
  bestScore: z.number(),
  combinedScore: z.number(),
  passedStrategies: z.array(z.string()),
  evaluations: z.array(SelectionEvaluation),
});
export const SelectionView = z.object({
  asOf: isoDate,
  source: z.string(),
  approvedStrategies: z.array(z.string()),
  regime: z
    .object({ regime: z.enum(["BULLISH", "SIDEWAYS", "BEARISH"]), score: z.number(), evidence: z.string() })
    .nullish(),
  scoringProfile: z.object({
    id: z.string(),
    name: z.string(),
    policy: z.enum(["STRICT", "AUTO_NORMALIZED"]),
    weights: z.record(z.string(), z.number()),
  }),
  evaluated: z.number().int(),
  passing: z.number().int(),
  skipped: z.record(z.string(), z.number().int()),
  shortlist: z.array(SelectionCandidate),
  almostQualified: z.array(SelectionCandidate),
});
export type SelectionView = z.infer<typeof SelectionView>;
export type SelectionCandidate = z.infer<typeof SelectionCandidate>;
export type SelectionEvaluation = z.infer<typeof SelectionEvaluation>;

/** One share's overview from `/api/v1/market/stocks/{symbol}/overview` (strategies, scores, regime). */
const OverviewBar = z.object({
  date: isoDate,
  open: z.number(),
  high: z.number(),
  low: z.number(),
  close: z.number(),
  volume: z.number(),
});
export const StockOverview = z.object({
  asOf: isoDate,
  source: z.string(),
  instrumentId: z.number(),
  symbol: z.string(),
  name: z.string(),
  /** Index codes whose current snapshot lists the share, for example NIFTY500. */
  indices: z.array(z.string()),
  lastBar: OverviewBar,
  previousBar: OverviewBar.nullable(),
  approvedStrategies: z.array(z.string()),
  scoringProfile: SelectionView.shape.scoringProfile,
  regime: SelectionView.shape.regime,
  /** A screener guard such as STALE or ILLIQUID; strategies were not evaluated. */
  selectionSkip: z.string().nullable(),
  evaluations: z.array(SelectionEvaluation),
  /** Null unless an approved strategy passed. */
  combinedScore: z.number().nullable(),
  passedStrategies: z.array(z.string()),
  discoverySkip: z.string().nullable(),
  discovery: z
    .object({
      score: z.number(),
      patterns: z.array(z.string()),
      factors: z.array(
        z.object({ id: z.string(), score: z.number(), weight: z.number(), evidence: z.string() }),
      ),
      unavailableFactors: z.array(z.string()),
      return20d: z.number().nullable(),
      return60d: z.number().nullable(),
      relativeStrength60d: z.number().nullable(),
      volumeRatio20d: z.number().nullable(),
      rsi14: z.number().nullable(),
      distanceFrom52wHigh: z.number().nullable(),
    })
    .nullable(),
});
export type StockOverview = z.infer<typeof StockOverview>;

/** Reusable long-running execution job snapshot and SSE event envelope. */
export const ExecutionStage = z.object({
  id: z.string(),
  name: z.string(),
  sequence: z.number().int(),
  status: z.enum(["pending", "running", "completed", "failed", "skipped"]),
  completed: z.number().int(),
  total: z.number().int(),
  message: z.string().nullable(),
  startedAt: instant.nullable(),
  finishedAt: instant.nullable(),
});
export const ExecutionJob = z.object({
  id: z.uuid(),
  type: z.string(),
  displayName: z.string(),
  status: z.enum(["QUEUED", "RUNNING", "COMPLETED", "FAILED", "CANCELLED"]),
  stages: z.array(ExecutionStage),
  currentStageId: z.string().nullable(),
  progressCompleted: z.number().int(),
  progressTotal: z.number().int(),
  message: z.string().nullable(),
  result: z.unknown().nullable(),
  error: z.string().nullable(),
  createdAt: instant,
  startedAt: instant.nullable(),
  finishedAt: instant.nullable(),
});
export type ExecutionJob = z.infer<typeof ExecutionJob>;
export const ExecutionJobEvent = z.object({
  eventId: z.number().int(),
  jobId: z.uuid(),
  type: z.string(),
  timestamp: instant,
  job: ExecutionJob,
});
export type ExecutionJobEvent = z.infer<typeof ExecutionJobEvent>;

export const ExecutionJobCancel = z.object({ cancellationRequested: z.boolean() });
/** GateController View (GET /dev/strategies/{id}/gate) */
const GateMetrics = z.object({
  trades: z.number().int(),
  winRate: z.number(),
  expectancy: z.number(),
  profitFactor: z.number().nullable(),
  totalNet: z.number(),
});
const FailureCohort = z.object({
  label: z.string(),
  trades: z.number().int(),
  winners: z.number().int(),
  winRate: z.number(),
  totalNet: z.number(),
  expectancy: z.number(),
});
const SignalFeatureSnapshot = z.object({
  version: z.string(),
  asOf: isoDate,
  signalScore: dec.nullable().optional(),
  return20: dec.nullable().optional(),
  return60: dec.nullable().optional(),
  rsi14: dec.nullable().optional(),
  volumeRatio20: dec.nullable().optional(),
  atrPct14: dec.nullable().optional(),
  distanceFrom52wHigh: dec.nullable().optional(),
  priceVsSma20: dec.nullable().optional(),
  priceVsSma50: dec.nullable().optional(),
  benchmarkReturn20: dec.nullable().optional(),
  relativeStrength20: dec.nullable().optional(),
  marketRegime: z.string(),
});
const FailureTradeExample = z.object({
  symbol: z.string(),
  signalDate: isoDate.optional(),
  entryDate: isoDate,
  entryPrice: dec.optional(),
  quantity: z.number().int().optional(),
  exitDate: isoDate,
  netPnl: z.number(),
  outcome: z.enum(["PROFIT", "LOSS", "FLAT"]).optional(),
  assessment: z.string().optional(),
  exitReason: z.string(),
  sessionsHeld: z.number().int(),
  plannedStopPrice: dec.nullable().optional(),
  plannedRiskPerShare: dec.nullable().optional(),
  actualRiskPerShare: dec.nullable().optional(),
  stopDistancePct: dec.nullable().optional(),
  netRealizedR: dec.nullable().optional(),
  entryType: z.string().nullable().optional(),
  entryTriggerPrice: dec.nullable().optional(),
  maxEntryPrice: dec.nullable().optional(),
  stopReason: z.string().nullable().optional(),
  plannedRewardRisk: dec.nullable().optional(),
  signalFeatures: SignalFeatureSnapshot.nullable().optional(),
  maePct: dec.optional(),
  mfePct: dec.optional(),
  invalidationRule: z.string().nullable().optional(),
  invalidationObservedDate: isoDate.nullable().optional(),
  invalidationLevel: dec.optional(),
  invalidationClose: dec.optional(),
  finalExitPrice: dec.optional(),
  postExitReturns: z
    .array(
      z.object({
        sessions: z.number().int(),
        date: isoDate.nullable(),
        close: dec,
        returnPct: dec,
        status: z.enum(["AVAILABLE", "MISSING_BAR", "INSUFFICIENT_HISTORY"]),
      }),
    )
    .optional(),
});
const ExitPolicyCounterfactual = z.object({
  policy: z.string(),
  description: z.string(),
  eligibleSignals: z.number().int(),
  closedTrades: z.number().int(),
  winners: z.number().int(),
  winRate: z.number(),
  totalNet: z.number(),
  expectancy: z.number(),
  profitFactor: z.number(),
  maxDrawdownPct: z.number(),
  oosStartEquity: z.number(),
  finalEquity: z.number(),
  averageOpenPositions: z.number(),
  maxOpenPositions: z.number().int(),
  // Added after the first persisted Failure Intelligence reports. Keep optional so
  // older completed jobs remain readable; newer backend reports still expose these fields.
  positionLimit: z.number().int().optional(),
  openAtEnd: z.number().int(),
  matchedTrades: z.number().int().optional(),
  matchedClosedTrades: z.number().int().optional(),
  matchedOpenAtEnd: z.number().int().optional(),
  matchedTotalNet: z.number().optional(),
  matchedExpectancy: z.number().optional(),
  matchedProfitFactor: z.number().optional(),
});
const StrategyFailureDiagnostics = z.object({
  trades: z.number().int(),
  winners: z.number().int(),
  losers: z.number().int(),
  winRate: z.number(),
  totalNet: z.number(),
  expectancy: z.number(),
  profitFactor: z.number(),
  topFiveWinnerSharePct: z.number(),
  byExitReason: z.array(FailureCohort),
  byHoldingPeriod: z.array(FailureCohort),
  byRsiAtSignal: z.array(FailureCohort).default([]),
  byVolumeRatioAtSignal: z.array(FailureCohort).default([]),
  byBreakoutExtensionAtSignal: z.array(FailureCohort).default([]),
  byMarketRegimeAtSignal: z.array(FailureCohort).default([]),
  byInvalidationRule: z.array(FailureCohort).default([]),
  worstTrades: z.array(FailureTradeExample),
  bestTrades: z.array(FailureTradeExample),
  interpretationLimits: z.array(z.string()),
  exitPolicyCounterfactuals: z.array(ExitPolicyCounterfactual).default([]),
  allTrades: z.array(FailureTradeExample).default([]),
});

export const GateView = z.object({
  strategy: z.string(),
  passed: z.boolean(),
  from: isoDate,
  oosStart: isoDate,
  to: isoDate,
  source: z.string(),
  benchmark: z.string(),
  settings: z.number().int(),
  candidateShares: z.number().int(),
  seconds: z.number(),
  chosenSetting: z.string(),
  checks: z.array(
    z.object({ name: z.string(), passed: z.boolean(), value: z.string(), threshold: z.string() }),
  ),
  outOfSample: GateMetrics,
  walkForward: GateMetrics,
  settingsBeatingNifty: z.number().int(),
  settingCount: z.number().int(),
  defaultMaxDrawdown: z.number(),
  caveats: z.array(z.string()),
  diagnostics: StrategyFailureDiagnostics.optional(),
});
export type GateView = z.infer<typeof GateView>;

/** Persistent human approval and paper-trading registration lifecycle. */
export const StrategyLifecycle = z.object({
  id: z.uuid(),
  strategyId: z.string(),
  strategyRef: z.string(),
  validationJobId: z.uuid(),
  status: z.enum(["APPROVED", "PAPER_TRADING", "PAUSED", "RETIRED"]),
  approvedBy: z.string(),
  approvalNote: z.string(),
  approvedAt: instant,
  deployedBy: z.string().nullable(),
  deploymentNote: z.string().nullable(),
  deployedAt: instant.nullable(),
  updatedAt: instant,
});
export type StrategyLifecycle = z.infer<typeof StrategyLifecycle>;
export const StrategyLifecycles = z.array(StrategyLifecycle);

// ---- Intraday opportunity radar and point-in-time evidence ----
export const IntradayOpportunity = z.object({
  id: z.number(),
  instrumentId: z.number(),
  symbol: z.string(),
  name: z.string(),
  signalType: z.enum(["OPENING_RANGE_BREAKOUT", "VWAP_RECLAIM", "FAILED_BREAKOUT"]),
  candleTime: instant,
  sessionDate: isoDate,
  close: z.number(),
  observedVwap: z.number(),
  referencePrice: z.number(),
  relativeVolume: z.number(),
  score: z.number(),
  rationale: z.string(),
  state: z.enum(["DISCOVERED", "QUALIFIED", "CONFIRMED", "INVALIDATED", "EXPIRED"]),
  version: z.number(),
  createdAt: instant,
  updatedAt: instant,
});
export type IntradayOpportunity = z.infer<typeof IntradayOpportunity>;
export const IntradayOpportunities = z.array(IntradayOpportunity);

export const ContextEvidence = z.object({
  source: z.string(),
  sourceRecordId: z.string(),
  revision: z.number(),
  eventAt: instant.nullable(),
  publishedAt: instant.nullable(),
  sourceAvailableAt: instant,
  effectiveFrom: instant.nullable(),
  effectiveTo: instant.nullable(),
  ingestedAt: instant,
  timestampQuality: z.enum(["VERIFIED", "PROVIDER_ASSERTED", "DATE_ONLY", "UNKNOWN"]),
  schemaVersion: z.string(),
  payloadJson: z.string(),
  provenanceJson: z.string(),
  retraction: z.boolean(),
  qualityStatus: z.string(),
});
export const ContextResult = z.object({
  type: z.enum(["SECTOR", "INSTITUTIONAL", "FUNDAMENTAL", "NEWS_EVENT"]),
  subjectKey: z.string(),
  decisionAt: instant,
  availability: z.enum(["AVAILABLE", "PARTIAL", "STALE", "UNAVAILABLE", "QUARANTINED"]),
  evidence: z.array(ContextEvidence),
  unavailableReason: z.string().nullable(),
});
export const RegimeView = z.object({
  status: z.string(),
  regime: z.string().nullable(),
  score: z.string().nullable(),
  evidence: z.string(),
  source: z.string().nullable(),
  asOf: isoDate,
});
export const OpportunityContextBundle = z.object({
  opportunityId: z.number(),
  symbol: z.string(),
  decisionTime: instant,
  sector: ContextResult,
  institutional: ContextResult,
  fundamental: ContextResult,
  news: ContextResult,
  marketRegime: RegimeView,
});
export type OpportunityContextBundle = z.infer<typeof OpportunityContextBundle>;

/** Read-only Upstox WebSocket and completed-candle persistence health. */
export const FeedMonitorStatus = z.object({
  feed: z.object({
    enabled: z.boolean(),
    configured: z.boolean(),
    running: z.boolean(),
    connecting: z.boolean(),
    connected: z.boolean(),
    state: z.enum([
      "DISABLED",
      "MISCONFIGURED",
      "SWITCHED_OFF",
      "CONNECTING",
      "CONNECTED_IDLE",
      "CONNECTED_UNSUBSCRIBED",
      "STREAMING",
      "CONNECTED_STALE",
      "RECONNECTING",
      "ERROR",
      "DISCONNECTED",
    ]),
    activeSubscriptions: z.number().int(),
    receivedTicks: z.number().int(),
    ticksLastMinute: z.number().int(),
    averageTicksPerSecond: z.number(),
    lastConnectedAt: instant.nullable(),
    lastDisconnectedAt: instant.nullable(),
    lastFrameAt: instant.nullable(),
    lastTickAt: instant.nullable(),
    lastReconnectAt: instant.nullable(),
    lastError: z.string().nullable(),
    observedAt: instant,
  }),
  nifty500: z.object({
    state: z.enum([
      "NOT_INITIALIZED",
      "SOURCE_ERROR",
      "SOURCE_STALE",
      "WAITING_FOR_INSTRUMENT_MASTER",
      "PARTIALLY_MAPPED",
      "READY",
    ]),
    constituents: z.number().int(),
    mappedSubscriptions: z.number().int(),
    unmappedConstituents: z.number().int(),
    refreshedAt: instant.nullable(),
    detail: z.string(),
  }),
  persistence: z.object({
    running: z.boolean(),
    queueDepth: z.number().int(),
    queueCapacity: z.number().int(),
    inFlight: z.number().int(),
    persistedCount: z.number().int(),
    failureCount: z.number().int(),
    overflowCount: z.number().int(),
    blocked: z.boolean(),
    lastPersistedAt: instant.nullable(),
    lastError: z.string().nullable(),
  }),
  observedAt: instant,
});
export type FeedMonitorStatus = z.infer<typeof FeedMonitorStatus>;

/** com.auratrade.overview.MarketOverview.IndexQuote */
const IndexQuote = z.object({
  symbol: z.string(),
  label: z.string(),
  loaded: z.boolean(),
  session: isoDate.nullable(),
  close: z.number().nullable(),
  change: z.number().nullable(),
  changePct: z.number().nullable(),
  spark: z.array(z.number()),
});
export type IndexQuote = z.infer<typeof IndexQuote>;

/** com.auratrade.overview.MarketOverview (GET /api/v1/market/overview, ADR 0070) */
export const MarketOverview = z.object({
  session: isoDate,
  market: z.enum(["PRE_OPEN", "OPEN", "CLOSED", "NON_TRADING_DAY", "UNKNOWN"]),
  computedAt: instant,
  source: z.string(),
  indices: z.array(IndexQuote),
  volatility: IndexQuote.nullable(),
  breadth: z
    .object({
      session: isoDate,
      advances: z.number().int(),
      declines: z.number().int(),
      unchanged: z.number().int(),
      skipped: z.number().int(),
      aboveSma50: z.number().int(),
      withSma50: z.number().int(),
      advancingPct: z.number(),
      aboveSma50Pct: z.number(),
    })
    .nullable(),
  sectors: z.array(
    z.object({
      label: z.string(),
      symbol: z.string(),
      loaded: z.boolean(),
      session: isoDate.nullable(),
      changePct: z.number().nullable(),
      change5Pct: z.number().nullable(),
      aboveEma50: z.boolean().nullable(),
    }),
  ),
  regime: z.object({
    label: z.string(),
    evidence: z.string(),
    conditions: z.array(
      z.object({
        id: z.string(),
        label: z.string(),
        met: z.boolean().nullable(),
        evidence: z.string(),
      }),
    ),
    met: z.number().int(),
    known: z.number().int(),
    total: z.number().int(),
  }),
  story: z.object({
    headline: z.string(),
    body: z.string(),
    tags: z.array(z.object({ label: z.string(), tone: z.enum(["positive", "negative", "neutral"]) })),
  }),
  caveats: z.array(z.string()),
});
export type MarketOverview = z.infer<typeof MarketOverview>;

/** com.auratrade.overview.TagEvidence.Stat: a tag's measured history from a recorded backtest. */
const TagStat = z.object({
  tag: z.string(),
  hitRatePct: z.number(),
  meanExcessPct: z.number(),
  medianExcessPct: z.number(),
  samples: z.number().int(),
});
export type TagStat = z.infer<typeof TagStat>;

/** com.auratrade.overview.OpportunityBoard (GET /api/v1/market/opportunities, ADR 0072) */
export const OpportunityBoard = z.object({
  session: isoDate,
  previousSession: isoDate.nullable(),
  computedAt: z.string(),
  source: z.string(),
  engine: z.object({
    scanned: z.number().int(),
    scored: z.number().int(),
    qualified: z.number().int(),
    minScore: z.number(),
    newToday: z.number().int().nullable(),
    tagCounts: z.record(z.string(), z.number().int()),
  }),
  cards: z.array(
    z.object({
      rank: z.number().int(),
      previousRank: z.number().int().nullable(),
      rankChange: z.number().int().nullable(),
      newToday: z.boolean(),
      symbol: z.string(),
      name: z.string(),
      score: z.number(),
      tags: z.array(z.string()),
      price: z
        .object({
          session: isoDate,
          close: z.number(),
          change: z.number().nullable(),
          changePct: z.number().nullable(),
          spark: z.array(z.number()),
        })
        .nullable(),
      bestTag: TagStat.nullable(),
      factors: z.array(z.object({ id: z.string(), score: z.number(), evidence: z.string() })),
      unavailableFactors: z.array(z.string()),
      return20d: z.number().nullable(),
      relativeStrength60d: z.number().nullable(),
      volumeRatio20d: z.number().nullable(),
      rsi14: z.number().nullable(),
      distanceFrom52wHigh: z.number().nullable(),
    }),
  ),
  evidence: z.object({
    study: z.object({
      name: z.string(),
      period: z.string(),
      horizonSessions: z.number().int(),
      measure: z.string(),
      reference: z.string(),
    }),
    control: TagStat,
    tags: z.record(z.string(), TagStat),
  }),
  caveats: z.array(z.string()),
});
export type OpportunityBoard = z.infer<typeof OpportunityBoard>;

/** com.auratrade.overview.StrategyHealth (GET /api/v1/strategies/health, ADR 0073) */
export const StrategyHealth = z.object({
  computedAt: z.string(),
  strategies: z.array(
    z.object({
      id: z.string(),
      name: z.string(),
      lifecycle: z.string().nullable(),
      validation: z
        .object({
          jobId: z.string(),
          ref: z.string().nullable(),
          finishedAt: z.string().nullable(),
          passed: z.boolean(),
          from: isoDate.nullable(),
          oosStart: isoDate.nullable(),
          to: isoDate.nullable(),
          checksPassed: z.number().int(),
          checksTotal: z.number().int(),
          checks: z.array(
            z.object({
              name: z.string().nullable(),
              passed: z.boolean(),
              value: z.string().nullable(),
              threshold: z.string().nullable(),
            }),
          ),
          oosTrades: z.number().int().nullable(),
          oosWinRatePct: z.number().nullable(),
          oosProfitFactor: z.number().nullable(),
          oosExpectancyInr: z.number().nullable(),
          maxDrawdownPct: z.number().nullable(),
          settingsBeatingNifty: z.number().int().nullable(),
          settingCount: z.number().int().nullable(),
        })
        .nullable(),
      lastAttempt: z
        .object({ status: z.string(), at: z.string().nullable(), error: z.string().nullable() })
        .nullable(),
    }),
  ),
  paper: z.array(
    z.object({
      id: z.number().int(),
      name: z.string(),
      screen: z.string(),
      active: z.boolean(),
      startedOn: isoDate,
      initialCapital: z.number(),
      session: isoDate.nullable(),
      equity: z.number().nullable(),
      positions: z.number().int().nullable(),
      returnPct: z.number().nullable(),
      niftyReturnPct: z.number().nullable(),
      closedTrades: z.number().int(),
      winningTrades: z.number().int(),
      strategyRef: z.string().nullable(),
    }),
  ),
  caveats: z.array(z.string()),
});
export type StrategyHealth = z.infer<typeof StrategyHealth>;

/** com.auratrade.overview.GroundedCopilot.Answer (POST /api/v1/copilot/ask, ADR 0073) */
export const CopilotAnswer = z.object({
  answer: z.string(),
  session: z.string().nullable(),
  facts: z.array(z.string()),
  unverifiedNumbers: z.array(z.string()),
  model: z.string().nullable(),
  tier: z.string().nullable(),
});
export type CopilotAnswer = z.infer<typeof CopilotAnswer>;

// ---- Move watch (ADR 0077): likely to move next session, in either direction. Not a buy list. ----

export const MoveNote = z.enum(["CLOSED_AT_HIGH_AFTER_RISE", "CLOSED_NEAR_LOW", "VOLUME_SPIKE"]);
export type MoveNote = z.infer<typeof MoveNote>;

/** com.auratrade.screener.MoveWatchService.Mover */
export const Mover = z.object({
  symbol: z.string(),
  name: z.string().nullable(),
  close: z.number(),
  volatilityPct: z.number(),
  changePct: z.number(),
  volumeRatio: dec,
  closeLocation: dec,
  volatilityRank: z.number(),
  notes: z.array(MoveNote),
});
export type Mover = z.infer<typeof Mover>;

/** com.auratrade.screener.MoveWatchService.Result */
export const MoveWatch = z.object({
  asOf: isoDate,
  source: z.string(),
  evaluated: z.number(),
  skipped: z.record(z.string(), z.number()),
  medianVolatilityPct: dec,
  basis: z.string(),
  movers: z.array(Mover),
});
export type MoveWatch = z.infer<typeof MoveWatch>;

// ---- Watchlists (ADR 0075): one per paper account. ----

/** com.auratrade.watchlist.WatchlistView.Row */
export const WatchlistRow = z.object({
  instrumentId: z.number().int(),
  symbol: z.string(),
  name: z.string().nullable(),
  addedAt: z.string(),
  addedBy: z.enum(["OWNER", "AUTO"]),
  addedFrom: z.enum(["RADAR", "STOCK_PAGE", "OTHER"]),
  note: z.string().nullable(),
  addedSession: z.string().nullable(),
  addedClose: z.number().nullable(),
  scoreAtAdd: z.number().nullable(),
  tagsAtAdd: z.array(z.string()),
  lastSession: z.string().nullable(),
  lastClose: z.number().nullable(),
  dayChangePct: z.number().nullable(),
  sinceAddedPct: z.number().nullable(),
  radar: z.object({
    session: z.string().nullable(),
    score: z.number().nullable(),
    tags: z.array(z.string()),
    rank: z.number().int().nullable(),
    onRadar: z.boolean(),
  }),
  live: z.object({
    price: z.number().nullable(),
    freshness: z.enum(["LIVE", "STALE", "UNAVAILABLE"]),
    at: z.string().nullable(),
  }),
  liveChangePct: z.number().nullable(),
});
export type WatchlistRow = z.infer<typeof WatchlistRow>;

/** com.auratrade.watchlist.WatchlistService.View */
export const Watchlist = z.object({
  accountId: z.number().int(),
  accountName: z.string(),
  source: z.string(),
  session: z.string().nullable(),
  count: z.number().int(),
  maxItems: z.number().int(),
  asOf: z.string(),
  items: z.array(WatchlistRow),
});
export type Watchlist = z.infer<typeof Watchlist>;

/** A 204 response: no body. */
export const NoContent = z.null();

// ---- Owner console and autonomy switches (ADR 0076). ----

/** com.auratrade.platform.autonomy.AutonomySwitches.Switch */
export const AutonomySwitch = z.object({
  enabled: z.boolean(),
  changedAt: z.string(),
  changedBy: z.string(),
  note: z.string().nullable(),
});
export type AutonomySwitch = z.infer<typeof AutonomySwitch>;

/** com.auratrade.api.OwnerConsoleController.AccountRow. Equity is the last end-of-day valuation. */
export const OwnerAccountRow = z.object({
  id: z.number().int(),
  name: z.string(),
  screen: z.string(),
  active: z.boolean(),
  status: AccountStatus.default("ACTIVE"),
  startedOn: z.string(),
  initialCapital: z.number(),
  cash: z.number(),
  equity: z.number(),
  equitySession: z.string().nullable(),
  returnPct: z.number(),
  positions: z.number().int(),
  maxPositions: z.number().int(),
  proposed: z.number().int(),
  approvedWaiting: z.number().int(),
  watchlist: z.number().int(),
  autonomySwitch: z.boolean(),
  autonomous: z.boolean(),
  // ADR 0079: who holds the account; null means the platform (owners).
  holderUserId: z.number().int().nullable(),
  holderUsername: z.string().nullable(),
  clonedFrom: z.number().int().nullable().default(null),
});
export type OwnerAccountRow = z.infer<typeof OwnerAccountRow>;

/** com.auratrade.api.OwnerConsoleController.Console */
/** com.auratrade.api.OwnerConsoleController.ShadowRow: read-only research accounts (ADR 0074). */
export const ShadowRow = z.object({
  id: z.number().int(),
  name: z.string(),
  strategyId: z.string(),
  strategyVersion: z.string(),
  startedOn: z.string(),
  active: z.boolean(),
  initialCapital: z.number(),
  equity: z.number(),
  equitySession: z.string().nullable(),
  returnPct: z.number(),
  trades: z.number().int(),
  drift: z.number().int(),
  hypothesis: z.string().nullable(),
});
export type ShadowRow = z.infer<typeof ShadowRow>;

export const OwnerConsole = z.object({
  master: AutonomySwitch,
  accounts: z.array(OwnerAccountRow),
  shadowAccounts: z.array(ShadowRow).default([]),
});
export type OwnerConsole = z.infer<typeof OwnerConsole>;

/** com.auratrade.platform.autonomy.AutonomySwitches.Event; accountId null is the master switch. */
export const AutonomyEvent = z.object({
  id: z.number().int(),
  accountId: z.number().int().nullable(),
  enabled: z.boolean(),
  changedAt: z.string(),
  changedBy: z.string(),
  note: z.string().nullable(),
});
export const AutonomyEvents = z.array(AutonomyEvent);
export type AutonomyEvent = z.infer<typeof AutonomyEvent>;

// ---- Jobs dashboard (ADR 0080): com.auratrade.operations.JobsDashboard, all computed in Java ----

const JobsProgress = z.object({
  measurable: z.boolean(),
  percent: z.number().nullable(),
  done: z.number().nullable(),
  total: z.number().nullable(),
  unit: z.string().nullable(),
  perHour: z.number().nullable(),
  estimatedFinish: instant.nullable(),
  basis: z.string().nullable(),
});
export type JobsProgress = z.infer<typeof JobsProgress>;

const JobRunView = z.object({
  id: z.number(),
  trigger: z.string(),
  windowFrom: isoDate.nullable(),
  windowTo: isoDate.nullable(),
  status: z.string(),
  itemsOk: z.number(),
  itemsFailed: z.number(),
  detail: z.string().nullable(),
  startedAt: instant,
  finishedAt: instant.nullable(),
  seconds: z.number().nullable(),
});
export type JobRunView = z.infer<typeof JobRunView>;

export const JobStatusName = z.enum([
  "RUNNING",
  "STALE",
  "SUCCEEDED",
  "PARTIAL",
  "FAILED",
  "SKIPPED",
  "WAITING_ON_LOCK",
  "DISABLED",
  "NEVER_RAN",
]);
export type JobStatusName = z.infer<typeof JobStatusName>;

const ScheduledJobView = z.object({
  name: z.string(),
  purpose: z.string().nullable(),
  schedule: z.object({
    cron: z.string().nullable(),
    words: z.string(),
    otherTriggers: z.string().nullable(),
    active: z.boolean(),
    nextRun: instant.nullable(),
  }),
  status: JobStatusName,
  statusDetail: z.string().nullable(),
  lock: z
    .object({ holder: z.string(), thisProcess: z.boolean(), leaseUntil: instant, held: z.boolean() })
    .nullable(),
  owed: z.object({
    due: z.boolean(),
    from: isoDate.nullable(),
    to: isoDate.nullable(),
    note: z.string().nullable(),
    error: z.string().nullable(),
  }),
  coveredThrough: isoDate.nullable(),
  lastTrigger: z
    .object({ trigger: z.string(), result: z.string(), at: instant, message: z.string().nullable() })
    .nullable(),
  running: JobRunView.nullable(),
  lastRun: JobRunView.nullable(),
  progress: JobsProgress,
  typicalSeconds: z.number().nullable(),
  typicalSample: z.number(),
  durations: z.array(z.object({ startedAt: instant, seconds: z.number(), status: z.string() })),
  history: z.array(JobRunView),
});
export type ScheduledJobView = z.infer<typeof ScheduledJobView>;

const ExecutionJobView = z.object({
  id: z.string(),
  type: z.string(),
  displayName: z.string(),
  status: z.string(),
  stageName: z.string().nullable(),
  stageNumber: z.number().nullable(),
  stageCount: z.number(),
  stageProgress: JobsProgress,
  message: z.string().nullable(),
  error: z.string().nullable(),
  createdAt: instant,
  startedAt: instant.nullable(),
  finishedAt: instant.nullable(),
  seconds: z.number().nullable(),
  cancellable: z.boolean(),
});
export type ExecutionJobView = z.infer<typeof ExecutionJobView>;

const BackfillView = z.object({
  id: z.number(),
  source: z.string(),
  interval: z.string(),
  from: isoDate,
  to: isoDate,
  series: z.string(),
  status: z.string(),
  pending: z.number(),
  done: z.number(),
  failed: z.number(),
  candlesStored: z.number(),
  percent: z.number(),
  finishedLastHour: z.number(),
  queuePosition: z.number().nullable(),
  estimatedFinish: instant.nullable(),
  lastError: z.string().nullable(),
  createdAt: instant,
  finishedAt: instant.nullable(),
});
export type BackfillView = z.infer<typeof BackfillView>;

export const JobsDashboard = z.object({
  generatedAt: instant,
  schedulesEnabled: z.boolean(),
  jobs: z.array(ScheduledJobView),
  executions: z.array(ExecutionJobView),
  backfills: z.object({
    overall: JobsProgress,
    itemsPerHour: z.number(),
    open: z.array(BackfillView),
    recent: z.array(BackfillView),
  }),
  notes: z.array(z.string()),
});
export type JobsDashboard = z.infer<typeof JobsDashboard>;

/** POST /api/v1/jobs/{name}/run (202) */
export const JobStarted = z.object({ job: z.string(), result: z.string() });
/** POST /api/v1/jobs/executions/{id}/cancel */
export const ExecutionCancelRequested = z.object({ id: z.string(), requested: z.boolean() });

// Operations Center (ADR 0082): GET /api/v1/operations/overview. Every value is counted in Java.
const OpsLevel = z.enum(["OK", "INFO", "WARN", "FAIL", "OFF"]);
export type OpsLevel = z.infer<typeof OpsLevel>;

export const OperationsOverview = z.object({
  generatedAt: instant,
  day: isoDate,
  status: z.enum(["HEALTHY", "ATTENTION", "FAILING"]),
  headline: z.string(),
  checksOk: z.number(),
  checksTotal: z.number(),
  checks: z.array(z.object({ name: z.string(), level: OpsLevel, detail: z.string().nullable() })),
  counts: z.object({
    runningNow: z.number(),
    runsToday: z.number(),
    completedToday: z.number(),
    failedToday: z.number(),
    executionsToday: z.number(),
  }),
  pipeline: z.array(
    z.object({
      job: z.string(),
      purpose: z.string().nullable(),
      level: OpsLevel,
      status: z.string(),
      schedule: z.string().nullable(),
      nextRun: instant.nullable(),
      lastStartedAt: instant.nullable(),
      lastSeconds: z.number().nullable(),
      lastItemsOk: z.number().nullable(),
      lastItemsFailed: z.number().nullable(),
      lastDetail: z.string().nullable(),
      coveredThrough: isoDate.nullable(),
      ranToday: z.boolean(),
    }),
  ),
  active: z.array(
    z.object({
      kind: z.string(),
      name: z.string(),
      detail: z.string().nullable(),
      level: OpsLevel,
      status: z.string(),
      progress: JobsProgress.nullable(),
      startedAt: instant.nullable(),
      seconds: z.number().nullable(),
    }),
  ),
  alerts: z.array(
    z.object({
      level: OpsLevel,
      title: z.string(),
      detail: z.string().nullable(),
      source: z.string(),
      at: instant.nullable(),
    }),
  ),
  timeline: z.array(
    z.object({ at: instant.nullable(), level: OpsLevel, source: z.string(), text: z.string() }),
  ),
  services: z.array(
    z.object({ name: z.string(), level: OpsLevel, state: z.string(), detail: z.string().nullable() }),
  ),
  resources: z.array(
    z.object({
      name: z.string(),
      unit: z.string(),
      value: z.number().nullable(),
      max: z.number().nullable(),
      series: z.array(z.number()),
      sampleSeconds: z.number(),
      source: z.string(),
    }),
  ),
  notes: z.array(z.string()),
});
export type OperationsOverview = z.infer<typeof OperationsOverview>;

/** com.auratrade.operations.OpsCopilot.Answer (POST /api/v1/operations/explain and /ask, ADR 0082) */
export const OpsAnswer = z.object({
  subject: z.string().nullable(),
  answer: z.string(),
  facts: z.array(z.string()),
  unverifiedNumbers: z.array(z.string()),
  model: z.string().nullable(),
  tier: z.string().nullable(),
  generatedAt: z.string(),
});
export type OpsAnswer = z.infer<typeof OpsAnswer>;
// ---- Sign-in (ADR 0079) ----

export const Role = z.enum(["OWNER", "ACCOUNT_USER"]);
export type Role = z.infer<typeof Role>;

/** The signed-in user. */
export const Me = z.object({
  id: z.number(),
  username: z.string(),
  displayName: z.string(),
  role: Role,
  mustChangePassword: z.boolean(),
});
export type Me = z.infer<typeof Me>;

// ---- Users, holders and notifications (ADR 0079 slice 2) ----

/** com.auratrade.api.OwnerUsersController.UserRow */
export const OwnerUser = z.object({
  id: z.number().int(),
  username: z.string(),
  displayName: z.string(),
  role: Role,
  active: z.boolean(),
  mustChangePassword: z.boolean(),
  lockedUntil: z.string().nullable(),
  lastSignInAt: z.string().nullable(),
  createdAt: z.string(),
  createdBy: z.string(),
  accounts: z.array(z.number().int()),
});
export type OwnerUser = z.infer<typeof OwnerUser>;
export const OwnerUsers = z.array(OwnerUser);

/** A user with a one-time password, shown once. */
export const UserWithPassword = z.object({ user: OwnerUser, oneTimePassword: z.string() });
export type UserWithPassword = z.infer<typeof UserWithPassword>;

export const NotificationKind = z.enum([
  "PLATFORM_AUTONOMY_OFF",
  "PLATFORM_AUTONOMY_ON",
  "ACCOUNT_ASSIGNED",
  "ACCOUNT_UNASSIGNED",
  "ACCOUNT_PAUSED",
  "ACCOUNT_CLOSED",
  "STRATEGY_VERSION_AVAILABLE",
  "ACCOUNT_RESET",
  "HOLDING_BELOW_STOP",
  "HOLDING_AT_RISK",
  "RECOMMENDATION_REVISED",
  "RECOMMENDATION_ENTRY_NEAR",
  "RECOMMENDATION_NEWS_RISK",
  "RECOMMENDATION_REGIME_CHANGED",
]);
export const UserNotification = z.object({
  id: z.number().int(),
  kind: z.string(),
  severity: z.enum(["INFO", "WARNING", "HIGH", "CRITICAL"]).default("INFO"),
  message: z.string(),
  link: z.string().nullable(),
  createdAt: z.string(),
  readAt: z.string().nullable(),
});
export type UserNotification = z.infer<typeof UserNotification>;
export const Inbox = z.object({ unread: z.number().int(), items: z.array(UserNotification) });
export type Inbox = z.infer<typeof Inbox>;

/** One account's autonomy as its holder sees it. */
export const AccountAutonomy = z.object({
  platformEnabled: z.boolean(),
  accountEnabled: z.boolean(),
  autonomous: z.boolean(),
});
export type AccountAutonomy = z.infer<typeof AccountAutonomy>;

// ---- Audit log (ADR 0079 slice 3) ----

/** com.auratrade.platform.audit.AuditLog.Entry */
export const AuditEntry = z.object({
  id: z.number().int(),
  at: z.string(),
  actor: z.string(),
  action: z.string(),
  targetType: z.string(),
  targetId: z.string().nullable(),
  accountId: z.number().int().nullable(),
  details: z.record(z.string(), z.unknown()),
});
export type AuditEntry = z.infer<typeof AuditEntry>;

/** com.auratrade.api.JobsDashboardController.History (GET /api/v1/jobs/{name}/history) */
export const JobHistory = z.object({
  history: z.object({
    job: z.string(),
    from: isoDate,
    to: isoDate,
    summary: z.object({
      runs: z.number(),
      succeeded: z.number(),
      partial: z.number(),
      failed: z.number(),
      running: z.number(),
      itemsOk: z.number(),
      itemsFailed: z.number(),
      typicalSeconds: z.number().nullable(),
      longestSeconds: z.number().nullable(),
    }),
    days: z.array(
      z.object({
        day: isoDate,
        succeeded: z.number(),
        partial: z.number(),
        failed: z.number(),
        running: z.number(),
      }),
    ),
    matching: z.number(),
    runs: z.array(JobRunView),
  }),
  actions: z.array(AuditEntry),
  rerun: z.object({ possible: z.boolean(), maxDays: z.number(), note: z.string() }),
});
export type JobHistory = z.infer<typeof JobHistory>;
export const AuditEntries = z.array(AuditEntry);
export const PaperActivityHealth = z.object({
  accountStatus: z.string(),
  strategy: z.string(),
  lastEvaluationAt: instant.nullable(),
  lastEvaluationSession: isoDate.nullable(),
  schedulerStatus: z.enum(["RUNNING", "SCHEDULED", "DISABLED"]),
  nextScheduledCheck: instant.nullable(),
  lastSchedulerTrigger: instant.nullable(),
  lastRunStatus: z.string(),
  lastRunAt: instant.nullable(),
  feedStatus: z.string(),
  lastFeedTick: instant.nullable(),
});
export type PaperActivityHealth = z.infer<typeof PaperActivityHealth>;

export const PaperSessionActivity = z.object({
  session: isoDate,
  events: AuditEntries,
  orders: PaperOrders,
  linkedOrders: PaperOrders.optional(),
  health: PaperActivityHealth.optional(),
});

// ---- Account settings versions (ADR 0079 slice 5) ----

/** com.auratrade.paperbroker.AccountSettings: fractions, as stored. */
export const AccountSettings = z.object({
  screen: z.string(),
  maxPositions: z.number().int(),
  riskPerTrade: z.number(),
  maxPosition: z.number(),
  atrMultiple: z.number(),
  maxHoldSessions: z.number().int(),
  regimeFilter: z.boolean(),
  slippageBps: z.number().int(),
});
export type AccountSettings = z.infer<typeof AccountSettings>;

export const SettingsVersion = z.object({
  accountId: z.number().int(),
  version: z.number().int(),
  settings: AccountSettings,
  effectiveFrom: isoDate,
  reason: z.string(),
  createdBy: z.string(),
  createdAt: z.string(),
});
export type SettingsVersion = z.infer<typeof SettingsVersion>;

/** com.auratrade.api.PaperTradingController.SettingsView */
export const SettingsView = z.object({
  currentVersion: z.number().int(),
  versions: z.array(SettingsVersion),
  screens: z.array(z.object({ name: z.string(), description: z.string(), lookback: z.number().int() })),
});
export type SettingsView = z.infer<typeof SettingsView>;

/** The edit request; percentages entered as percent. */
export type SettingsEdit = {
  screen?: string;
  maxPositions?: number;
  riskPct?: number;
  maxPositionPct?: number;
  atrMultiple?: number;
  maxHold?: number;
  regime?: boolean;
  slippageBps?: number;
  reason: string;
};
/** com.auratrade.paperbroker.PaperTradingService.ManualBuyPreview (ADR 0081). Money is display only. */
export const ManualBuyPreview = z.object({
  accountId: z.number(),
  accountName: z.string(),
  symbol: z.string(),
  signalDate: isoDate,
  fillDate: isoDate,
  decideBy: instant,
  referencePrice: z.number().nullable(),
  atr: z.number().nullable(),
  atrMultiple: z.number(),
  stopPrice: z.number().nullable(),
  suggestedQuantity: z.number(),
  byRisk: z.number(),
  byPositionCap: z.number(),
  byCash: z.number(),
  equity: z.number(),
  cashAvailable: z.number(),
  freeSlots: z.number(),
  estimatedValue: z.number().nullable(),
  riskAmount: z.number().nullable(),
  blockers: z.array(z.string()),
  warnings: z.array(z.string()),
});
export type ManualBuyPreview = z.infer<typeof ManualBuyPreview>;

// ---- Screen vs Radar (GET /api/v1/market/screen-vs-radar) ----

/** com.auratrade.overview.ScreenRadarComparison.ScreenPick */
export const ScreenRadarScreenPick = z.object({
  rank: z.number(),
  symbol: z.string(),
  name: z.string(),
  score: z.number(),
  reason: z.string(),
  radarRank: z.number().nullable(),
  radarScore: z.number().nullable(),
  radarTags: z.array(z.string()),
});

/** com.auratrade.overview.ScreenRadarComparison.RadarPick */
export const ScreenRadarRadarPick = z.object({
  rank: z.number(),
  symbol: z.string(),
  name: z.string(),
  score: z.number(),
  tags: z.array(z.string()),
  screenRank: z.number().nullable(),
});

/** com.auratrade.overview.ScreenRadarComparison.Result */
export const ScreenRadarComparison = z.object({
  session: isoDate,
  screen: z.string(),
  screenDescription: z.string(),
  radarQualified: z.number(),
  overlap: z.number(),
  screenPicks: z.array(ScreenRadarScreenPick),
  radarTop: z.array(ScreenRadarRadarPick),
});
export type ScreenRadarComparison = z.infer<typeof ScreenRadarComparison>;

// ---- Omega link (GET /api/v1/owner/omega-link/...) ----

const OmegaLinkCounts = z.object({ pending: z.number(), settled: z.number(), dead: z.number() });

/** com.auratrade.omegabridge.OmegaLinkService.Status */
export const OmegaLinkStatus = z.object({
  enabled: z.boolean(),
  fixtureAccountId: z.number().nullable(),
  lastAllowedSession: isoDate.nullable(),
  sent: OmegaLinkCounts,
  received: OmegaLinkCounts,
  lastSentAt: z.string().nullable(),
  lastReceivedAt: z.string().nullable(),
  reconciliation: z.object({ checkedAt: z.string(), status: z.string(), issues: z.string() }).nullable(),
  limits: z.array(z.string()),
});
export type OmegaLinkStatus = z.infer<typeof OmegaLinkStatus>;

/** com.auratrade.omegabridge.OmegaLinkService.RecommendationView: a recommendation or an abstention. */
export const OmegaRecommendation = z.object({
  recommendationId: z.string(),
  type: z.string(),
  symbol: z.string(),
  weight: z.number().nullable(),
  createdAt: z.string(),
  validUntil: z.string().nullable(),
  eligibility: z.string(),
  state: z.string(),
  reason: z.string().nullable(),
  omegaReason: z.string().nullable(),
  entryOrderId: z.number().nullable(),
  exitOrderId: z.number().nullable(),
  forecast: z.string().nullable(),
});
export type OmegaRecommendation = z.infer<typeof OmegaRecommendation>;

/** com.auratrade.omegabridge.OmegaLinkService.TraceRow */
export const OmegaTraceRow = z.object({
  direction: z.string(),
  seq: z.number(),
  id: z.string(),
  type: z.string(),
  correlationId: z.string(),
  causationId: z.string(),
  createdAt: z.string(),
  status: z.string(),
  reason: z.string().nullable(),
  payload: z.string(),
});

/** Recent event-latency samples and data gaps from the Market Intelligence trace service. */
export const IntelligenceLatency = z.array(
  z.object({
    source: z.string(),
    eventType: z.string(),
    stage: z.string(),
    samples: z.number(),
    missing: z.number(),
    invalid: z.number(),
    p50Ms: z.number().nullable(),
    p95Ms: z.number().nullable(),
    p99Ms: z.number().nullable(),
  }),
);

/**
 * OM-36 synthetic Omega research runs (owner only, ADR research demonstrator). Every run is labelled
 * synthetic; the evaluator never runs, so a result is never evidence.
 */
export const OmegaHealth = z.object({ status: z.string(), reason: z.string() });
export type OmegaHealth = z.infer<typeof OmegaHealth>;

export const OmegaReceipt = z.object({
  runId: z.string(),
  state: z.string(),
  label: z.string(),
  provenance: z.string(),
  expiresAt: z.string(),
});
export type OmegaReceipt = z.infer<typeof OmegaReceipt>;

export const OmegaRunStatus = z.object({
  runId: z.string(),
  state: z.string(),
  reason: z.string().nullish(),
  label: z.string(),
  provenance: z.string(),
  expiresAt: z.string(),
  output: z.record(z.string(), z.string()).nullish(),
  evaluatorStatus: z.string().nullish(),
});
export type OmegaRunStatus = z.infer<typeof OmegaRunStatus>;
