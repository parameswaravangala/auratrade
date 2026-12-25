/**
 * Every backend call the UI makes, in one place. Today these hit the dev-profile endpoints; when the
 * backend adds `/api/v1` (ADR 0019) only this file changes.
 */
import {
  queryOptions,
  useMutation,
  useQueries,
  useQuery,
  useQueryClient,
  type QueryClient,
} from "@tanstack/react-query";
import { z } from "zod";
import { useContext, useEffect, useMemo, useSyncExternalStore } from "react";
import { RealtimeContext } from "@/features/realtime/realtime-context";
import { getJson, signIn } from "./client";
import {
  OmegaHealth,
  OmegaReceipt,
  OmegaRunStatus,
  OmegaLinkStatus,
  OmegaRecommendation,
  OmegaTraceRow,
  ScreenRadarComparison,
  IntelligenceLatency,
  AccountAutonomy,
  AccountStatus,
  SettingsVersion,
  SettingsView,
  type SettingsEdit,
  AuditEntries,
  AutonomyEvents,
  Inbox,
  OwnerUser,
  OwnerUsers,
  UserWithPassword,
  Me,
  AutonomySwitch,
  Candles,
  OwnerConsole,
  DecideOutcomes,
  CalendarCoverage,
  Freshness,
  GateView,
  ExecutionJob,
  ExecutionJobCancel,
  Health,
  SelectionView,
  MoveWatch,
  StockOverview,
  DiscoveryView,
  IngestionResult,
  BackfillStatuses,
  JobRuns,
  JobTriggered,
  LlmResult,
  PaperAccount,
  PaperAccounts,
  DecisionBrief,
  PaperPerformance,
  PaperAccountView,
  HoldingSuggestions,
  PaperLiveValuation,
  PaperOrder,
  ManualBuyPreview,
  PaperOrders,
  PaperSessionActivity,
  PaperTrades,
  PaperSignalSnapshots,
  PortfolioReport,
  Resolution,
  ScreenInfos,
  ScreenResult,
  SeriesCounts,
  SpendReport,
  SweepReport,
  StrategyLifecycle,
  StrategyLifecycles,
  IntradayOpportunities,
  OpportunityContextBundle,
  FeedMonitorStatus,
  MarketOverview,
  OpportunityBoard,
  StrategyHealth,
  CopilotAnswer,
  NoContent,
  Watchlist,
  WatchlistRow,
  JobHistory,
  JobsDashboard,
  OperationsOverview,
  OpsAnswer,
  JobStarted,
  ExecutionCancelRequested,
} from "./schemas";

export const JOBS = ["instrument-master", "eod-candles"] as const;
export type JobName = (typeof JOBS)[number];

export const keys = {
  health: ["health"] as const,
  runs: ["jobs", "runs"] as const,
  backfills: ["marketdata", "backfills"] as const,
  series: ["instruments", "series"] as const,
  spend: ["llm", "spend"] as const,
  resolve: (name: string) => ["resolve", name] as const,
  candles: (symbol: string, from: string, to: string) => ["candles", symbol, from, to] as const,
  screens: ["screener", "screens"] as const,
  shortlist: (screen: string) => ["screener", "run", screen] as const,
  freshness: ["marketdata", "freshness"] as const,
  coverage: ["calendar", "coverage"] as const,
  portfolio: (p: PortfolioParams) => ["backtest", "portfolio", p] as const,
  sweep: (p: SweepParams) => ["backtest", "sweep", p] as const,
  paper: ["paper"] as const,
  paperAccounts: ["paper", "accounts"] as const,
  paperAccount: (id: number) => ["paper", "account", id] as const,
  paperOrders: (id: number) => ["paper", "orders", id] as const,
  paperTrades: (id: number) => ["paper", "trades", id] as const,
  paperSignalSnapshots: (id: number) => ["paper", "signal-snapshots", id] as const,
};

export function useHealth() {
  return useQuery({
    queryKey: keys.health,
    queryFn: ({ signal }) => getJson("/actuator/health", Health, { signal }),
    refetchInterval: 15_000,
    retry: false,
  });
}

/** Job runs refresh every 5 s while any run is still RUNNING, otherwise every 30 s. */
export function useJobRuns(limit = 50) {
  return useQuery({
    queryKey: keys.runs,
    queryFn: ({ signal }) => getJson(`/dev/jobs/runs?limit=${limit}`, JobRuns, { signal }),
    refetchInterval: (q) => (q.state.data?.some((r) => r.status === "RUNNING") ? 5_000 : 30_000),
  });
}

/** Backfill requests, newest first (the server caps the list at 100). Refreshed every 30 s. */
export function useBackfills(limit = 100) {
  return useQuery({
    queryKey: keys.backfills,
    queryFn: ({ signal }) =>
      getJson(`/dev/marketdata/backfills?limit=${limit}`, BackfillStatuses, { signal }),
    refetchInterval: 30_000,
  });
}

export function useSeriesCounts() {
  return useQuery({
    queryKey: keys.series,
    queryFn: ({ signal }) => getJson("/dev/marketdata/instruments/series", SeriesCounts, { signal }),
    staleTime: 5 * 60_000,
  });
}

export function useSpend() {
  return useQuery({
    queryKey: keys.spend,
    queryFn: ({ signal }) => getJson("/dev/llm/spend", SpendReport, { signal }),
    refetchInterval: 60_000,
  });
}

export function useResolve(name: string) {
  const trimmed = name.trim();
  return useQuery({
    queryKey: keys.resolve(trimmed),
    queryFn: ({ signal }) =>
      getJson(`/dev/marketdata/resolve?name=${encodeURIComponent(trimmed)}`, Resolution, { signal }),
    enabled: trimmed.length > 0,
    staleTime: 60_000,
    retry: false,
  });
}

const candlesQuery = (symbol: string, from: string, to: string) => ({
  queryKey: keys.candles(symbol, from, to),
  queryFn: ({ signal }: { signal: AbortSignal }) =>
    getJson(`/api/v1/market/stocks/${encodeURIComponent(symbol)}/candles?from=${from}&to=${to}`, Candles, {
      signal,
    }),
  enabled: symbol.length > 0,
  retry: false,
});

export function useCandles(symbol: string, from: string, to: string) {
  return useQuery(candlesQuery(symbol, from, to));
}

/** Dev only: asks the provider for candles, validates and stores them. */
export function useLoadCandles() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { symbol: string; from: string; to: string }) =>
      getJson(
        `/dev/marketdata/candles/load?symbol=${encodeURIComponent(v.symbol)}&interval=DAY&from=${v.from}` +
          `&to=${v.to}`,
        IngestionResult,
        { method: "POST" },
      ),
    onSettled: (_d, _e, v) => qc.invalidateQueries({ queryKey: ["candles", v.symbol] }),
  });
}

/** Dev only: runs whatever the job still owes. */
export function useRunJob() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (job: JobName) => getJson(`/dev/jobs/${job}/run`, JobTriggered, { method: "POST" }),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.runs }),
  });
}

/** Read-only question through the LLM gateway. The answer is untrusted text. */
export function useAsk() {
  return useMutation({
    mutationFn: (prompt: string) =>
      getJson("/dev/llm/ask?agent=ADHOC_CHAT", LlmResult, {
        method: "POST",
        body: JSON.stringify({ prompt }),
        contentType: "application/json",
      }),
  });
}

// ---- Playbook lab: screener and backtests (all computed in Java) ----

export function useScreens() {
  return useQuery({
    queryKey: keys.screens,
    queryFn: ({ signal }) => getJson("/dev/screener/screens", ScreenInfos, { signal }),
    staleTime: Infinity,
  });
}

/** Today's shortlist for one screen, on the newest stored data. Takes several seconds. */
export function useShortlist(screen: string | undefined, limit = 10) {
  return useQuery({
    queryKey: keys.shortlist(screen ?? ""),
    queryFn: ({ signal }) =>
      getJson(`/dev/screener/${encodeURIComponent(screen ?? "")}?limit=${limit}`, ScreenResult, { signal }),
    enabled: !!screen,
    staleTime: 10 * 60_000,
    retry: false,
  });
}

/** Settings for one portfolio simulation; names match the backend's request parameters. */
export type PortfolioParams = {
  screen: string;
  from: string;
  to: string;
  atrMultiple: number;
  maxHold: number;
  regime: boolean;
  riskPct: number;
  maxPositions: number;
  costs: boolean;
};

export type SweepParams = { screen: string; from: string; split: string; to: string };

const query = (p: Record<string, string | number | boolean>) =>
  new URLSearchParams(Object.entries(p).map(([k, v]) => [k, String(v)])).toString();

/**
 * Backtests take one to several minutes, so they run only when asked (`params` set) and the result
 * is kept for these exact settings. No abort signal: leaving the screen must not throw away a run.
 */
const LONG_RUN = { staleTime: Infinity, gcTime: 60 * 60_000, retry: false } as const;

export function usePortfolio(params: PortfolioParams | null) {
  return useQuery({
    queryKey: keys.portfolio(params ?? EMPTY_PORTFOLIO),
    queryFn: () => getJson(`/dev/backtest/portfolio?${query(params ?? EMPTY_PORTFOLIO)}`, PortfolioReport),
    enabled: params !== null,
    ...LONG_RUN,
  });
}

export function useSweep(params: SweepParams | null) {
  return useQuery({
    queryKey: keys.sweep(params ?? EMPTY_SWEEP),
    queryFn: () => getJson(`/dev/backtest/sweep?${query(params ?? EMPTY_SWEEP)}`, SweepReport),
    enabled: params !== null,
    ...LONG_RUN,
  });
}

/**
 * The settings of the newest backtest of `kind` for `screen` still in the cache, running or done, so
 * a result survives leaving the page and coming back (for example to open a share in the dossier).
 */
export function lastRun<K extends "portfolio" | "sweep">(
  qc: QueryClient,
  kind: K,
  screen: string,
): (K extends "portfolio" ? PortfolioParams : SweepParams) | null {
  type P = K extends "portfolio" ? PortfolioParams : SweepParams;
  let best: { at: number; params: P } | null = null;
  for (const q of qc.getQueryCache().findAll({ queryKey: ["backtest", kind] })) {
    const params = q.queryKey[2] as P | undefined;
    if (params?.screen !== screen) continue;
    const s = q.state;
    const at =
      s.fetchStatus === "fetching" ? Number.MAX_SAFE_INTEGER : Math.max(s.dataUpdatedAt, s.errorUpdatedAt);
    if (at > 0 && (!best || at > best.at)) best = { at, params };
  }
  return best?.params ?? null;
}

const EMPTY_PORTFOLIO: PortfolioParams = {
  screen: "",
  from: "",
  to: "",
  atrMultiple: 0,
  maxHold: 0,
  regime: false,
  riskPct: 0,
  maxPositions: 0,
  costs: true,
};
const EMPTY_SWEEP: SweepParams = { screen: "", from: "", split: "", to: "" };

// ---- Paper trading (ADR 0024). Code proposes, a person decides every order. ----

const PAPER = "/api/v1/paper";

export function usePaperAccounts() {
  return useQuery({
    queryKey: keys.paperAccounts,
    queryFn: ({ signal }) => getJson(`${PAPER}/accounts`, PaperAccounts, { signal }),
    staleTime: 60_000,
  });
}

/** One account with its positions, proposed orders and equity. */
export function usePaperAccount(id: number | undefined) {
  return useQuery({
    queryKey: keys.paperAccount(id ?? 0),
    queryFn: ({ signal }) => getJson(`${PAPER}/accounts/${String(id)}`, PaperAccountView, { signal }),
    enabled: id !== undefined,
    refetchInterval: 5_000,
  });
}

/** The morning brief: batch totals, order size against traded value, distance to stop (B-045). */
export function useDecisionBrief(id: number | undefined) {
  return useQuery({
    queryKey: ["paper", "decision-brief", id ?? 0] as const,
    queryFn: ({ signal }) =>
      getJson(`${PAPER}/accounts/${String(id)}/decision-brief`, DecisionBrief, { signal }),
    enabled: id !== undefined,
    refetchInterval: 5_000,
  });
}

/** Equity against Nifty 50, trade statistics and go-live progress (B-046). Changes once a day. */
export function usePaperPerformance(id: number | undefined) {
  return useQuery({
    queryKey: ["paper", "performance", id ?? 0] as const,
    queryFn: ({ signal }) =>
      getJson(`${PAPER}/accounts/${String(id)}/performance`, PaperPerformance, { signal }),
    enabled: id !== undefined,
    refetchInterval: 300_000,
  });
}

/** Live mark-to-market for held instruments, refreshed independently of the slower paper ledger. */
const NamedInstrument = z.object({ symbol: z.string(), instrumentId: z.number().int().positive() });

/** Instrument ids for symbols, to ask for their live prices. Only while live prices are on. */
export function useInstrumentIds(symbols: readonly string[]) {
  const on = useContext(RealtimeContext) !== null;
  const wanted = [...new Set(symbols)].sort();
  const query = useQuery({
    queryKey: ["market", "instrument-ids", wanted.join(",")] as const,
    queryFn: ({ signal }) =>
      getJson(
        `/api/v1/market/instruments?${wanted.map((s) => `symbols=${encodeURIComponent(s)}`).join("&")}`,
        z.array(NamedInstrument),
        { signal },
      ),
    enabled: on && wanted.length > 0 && wanted.length <= 50,
    staleTime: 10 * 60_000,
    retry: false,
  });
  return useMemo(() => new Map((query.data ?? []).map((r) => [r.symbol, r.instrumentId])), [query.data]);
}

/** What news, price and limits suggest for each holding of one account. */
export function useHoldingSuggestions(id: number) {
  return useQuery({
    queryKey: ["paper", "suggestions", id] as const,
    queryFn: ({ signal }) =>
      getJson(`${PAPER}/accounts/${String(id)}/suggestions`, HoldingSuggestions, { signal }),
    refetchInterval: 30_000,
    retry: false,
  });
}

export function usePaperLiveValuation(id: number | undefined) {
  const realtime = useContext(RealtimeContext);
  const pushed = useSyncExternalStore(
    realtime?.subscribe ?? emptyValuationSubscribe,
    () => (id === undefined ? undefined : realtime?.getValuation(id)),
    () => undefined,
  );
  useEffect(() => {
    if (realtime && id !== undefined) return realtime.registerAccount(id);
  }, [realtime, id]);
  const query = useQuery({
    queryKey: ["paper", "live-valuation", id ?? 0] as const,
    queryFn: ({ signal }) =>
      getJson(`${PAPER}/accounts/${String(id)}/live-valuation`, PaperLiveValuation, { signal }),
    enabled: id !== undefined,
    // Keep the authenticated REST snapshot as a recovery and access-check path.
    refetchInterval: 2_000,
    retry: false,
  });
  const snapshot = query.data;
  const data =
    !query.isError &&
    pushed &&
    snapshot &&
    pushed.accountId === id &&
    Date.parse(pushed.asOf) > Date.parse(snapshot.asOf)
      ? pushed
      : snapshot;
  return { ...query, data };
}

const emptyValuationSubscribe = () => () => {};

/** The account's newest orders in every status, for the decision log. */
export function usePaperOrders(id: number | undefined, limit = 50) {
  return useQuery({
    queryKey: keys.paperOrders(id ?? 0),
    queryFn: ({ signal }) =>
      getJson(`${PAPER}/accounts/${String(id)}/orders?limit=${limit}`, PaperOrders, { signal }),
    enabled: id !== undefined,
    refetchInterval: 5_000,
  });
}

export function usePaperTrades(id: number | undefined) {
  return useQuery({
    queryKey: keys.paperTrades(id ?? 0),
    queryFn: ({ signal }) => getJson(`${PAPER}/accounts/${String(id)}/trades`, PaperTrades, { signal }),
    enabled: id !== undefined,
  });
}

/** Immutable entry-time evidence captured for the account's paper BUY proposals. */
export function usePaperSignalSnapshots(id: number | undefined) {
  return useQuery({
    queryKey: keys.paperSignalSnapshots(id ?? 0),
    queryFn: ({ signal }) =>
      getJson(`${PAPER}/accounts/${String(id)}/signal-snapshots`, PaperSignalSnapshots, { signal }),
    enabled: id !== undefined,
  });
}

const paperStrategyPlans = z.array(
  z.object({
    runId: z.number(),
    strategy: z.string(),
    version: z.string(),
    entryRule: z.enum(["BUY_STOP", "NEXT_OPEN"]),
    entry: z.number(),
    entryCap: z.number(),
    stop: z.number(),
    targets: z.array(z.number()),
    invalidation: z.number().nullable(),
    holdSessions: z.number(),
    lastEntrySession: z.string(),
    maxShares: z.number(),
  }),
);

export function usePaperStrategyPlans(orderId: number, enabled: boolean) {
  return useQuery({
    queryKey: [...keys.paper, "strategy-plans", orderId],
    queryFn: ({ signal }) =>
      getJson(`${PAPER}/orders/${String(orderId)}/strategy-plans`, paperStrategyPlans, { signal }),
    enabled,
  });
}

export type Decision = {
  orderId: number;
  approve: boolean;
  note: string;
  /** BUY only: fewer shares than proposed (1 to the proposed quantity). */
  quantity?: number;
  /** BUY: highest acceptable fill; SELL: lowest. */
  limitPrice?: number;
  strategyRunId?: number;
};

/**
 * Approves or rejects one PROPOSED order. The backend refuses after 09:15 IST on the fill date and
 * records who decided and why. Never retried: a decision is sent once, on a person's click.
 */
export function useDecide() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (d: Decision) =>
      getJson(`${PAPER}/orders/${String(d.orderId)}/${d.approve ? "approve" : "reject"}`, PaperOrder, {
        method: "POST",
        body: JSON.stringify({
          note: d.note,
          ...(d.quantity !== undefined && { quantity: d.quantity }),
          ...(d.limitPrice !== undefined && { limitPrice: d.limitPrice }),
          ...(d.strategyRunId !== undefined && { strategyRunId: d.strategyRunId }),
        }),
        contentType: "application/json",
      }),
    retry: false,
    onSettled: () => qc.invalidateQueries({ queryKey: keys.paper }),
  });
}

export type ManyDecisions = { orderIds: number[]; approve: boolean; note: string };
export type DecisionOutcome = { orderId: number; ok: boolean; message: string | null };

/**
 * Decides several orders the person ticked and confirmed together, in one call. The backend decides
 * each on its own and reports every outcome; a refusal does not stop the rest. No quantity or limit:
 * edits go through the single-order approval.
 */
export function useDecideMany() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (d: ManyDecisions): Promise<DecisionOutcome[]> => {
      const out = await getJson(`${PAPER}/orders/decide`, DecideOutcomes, {
        method: "POST",
        body: JSON.stringify(d),
        contentType: "application/json",
      });
      return out.map((o) => ({ orderId: o.orderId, ok: o.ok, message: o.error }));
    },
    retry: false,
    onSettled: () => qc.invalidateQueries({ queryKey: keys.paper }),
  });
}

/** Data freshness in trading sessions (ADR 0026). Refreshed every minute; it changes only at EOD. */
export function useFreshness() {
  return useQuery({
    queryKey: keys.freshness,
    queryFn: ({ signal }) => getJson("/api/v1/marketdata/freshness", Freshness, { signal }),
    refetchInterval: 60_000,
    retry: false,
  });
}

/** What the trading calendar covers, and the next and last sessions (ADR 0026). */
export function useCalendarCoverage() {
  return useQuery({
    queryKey: keys.coverage,
    queryFn: ({ signal }) => getJson("/api/v1/calendar/coverage", CalendarCoverage, { signal }),
    staleTime: 60 * 60_000,
    retry: false,
  });
}

/** The stock shortlist from the strategies that have passed their gate (plan P1, ADR 0044). */
export function useSelection(limit = 10) {
  return useQuery({
    queryKey: ["selection", limit] as const,
    queryFn: ({ signal }) => getJson(`/dev/selection?limit=${limit}`, SelectionView, { signal }),
    refetchInterval: 5 * 60_000,
    retry: false,
  });
}

/** Submit a long-running strategy validation job. Progress arrives over SSE, not polling. */
export function useSubmitGateJob() {
  return useMutation({
    mutationFn: (p: { strategyId: string; from?: string; oosStart?: string; to?: string }) => {
      const params = new URLSearchParams();
      if (p.from) params.set("from", p.from);
      if (p.oosStart) params.set("oosStart", p.oosStart);
      if (p.to) params.set("to", p.to);
      const suffix = params.size ? "?" + params.toString() : "";
      return getJson(
        "/dev/strategies/" + encodeURIComponent(p.strategyId) + "/gate/jobs" + suffix,
        ExecutionJob,
        { method: "POST" },
      );
    },
  });
}

export type PortfolioJobParams = {
  screen: string;
  from: string;
  to: string;
  initialCapital: number;
  maxPositions: number;
  riskPct: number;
  maxPositionPct: number;
  atrMultiple: number;
  maxHold: number;
  slippageBps: number;
  costs: boolean;
  regime: boolean;
};

/**
 * Submit a portfolio backtest; results and progress are delivered through the shared execution-job stream.
 */
export function useSubmitPortfolioJob() {
  return useMutation({
    mutationFn: (params: PortfolioJobParams) =>
      getJson("/dev/backtest/portfolio/jobs", ExecutionJob, {
        method: "POST",
        body: JSON.stringify(params),
        contentType: "application/json",
      }),
  });
}

export function useCancelExecutionJob() {
  return useMutation({
    mutationFn: (jobId: string) =>
      getJson("/dev/execution-jobs/" + encodeURIComponent(jobId) + "/cancel", ExecutionJobCancel, {
        method: "POST",
      }),
  });
}

/**
 * A strategy's gate report (plan P2, ADR 0045). It replays the history, which takes minutes, so it
 * runs only when asked, never on page load.
 */
export function useGate(strategyId: string | null) {
  return useQuery({
    queryKey: ["gate", strategyId] as const,
    queryFn: ({ signal }) =>
      getJson(`/dev/strategies/${encodeURIComponent(strategyId ?? "")}/gate`, GateView, { signal }),
    enabled: false,
    retry: false,
    staleTime: Infinity,
  });
}

/** Persistent lifecycle decisions for a registered strategy. */
export function useStrategyLifecycle(strategyId: string) {
  return useQuery({
    queryKey: ["strategy-lifecycle", strategyId] as const,
    queryFn: ({ signal }) =>
      getJson("/dev/strategies/" + encodeURIComponent(strategyId) + "/lifecycle", StrategyLifecycles, {
        signal,
      }),
    staleTime: 5_000,
  });
}

export function useApproveStrategy() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (p: { strategyId: string; validationJobId: string; approvedBy: string; note: string }) =>
      getJson("/dev/strategies/" + encodeURIComponent(p.strategyId) + "/approve", StrategyLifecycle, {
        method: "POST",
        body: JSON.stringify({
          validationJobId: p.validationJobId,
          approvedBy: p.approvedBy,
          note: p.note,
        }),
        contentType: "application/json",
      }),
    onSuccess: (_data, p) => qc.invalidateQueries({ queryKey: ["strategy-lifecycle", p.strategyId] }),
  });
}

export function useDeployStrategyToPaper() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (p: {
      lifecycleId: string;
      paperAccountId: number;
      deployedBy: string;
      note: string;
      strategyId: string;
    }) =>
      getJson(
        "/dev/strategies/lifecycle/" + encodeURIComponent(p.lifecycleId) + "/paper-deploy",
        StrategyLifecycle,
        {
          method: "POST",
          body: JSON.stringify({
            paperAccountId: p.paperAccountId,
            deployedBy: p.deployedBy,
            note: p.note,
          }),
          contentType: "application/json",
        },
      ),
    onSuccess: (_data, p) => qc.invalidateQueries({ queryKey: ["strategy-lifecycle", p.strategyId] }),
  });
}

// ---- Intraday opportunity intelligence ----
export const keysIntraday = {
  opportunities: (state?: string, currentSession = false) =>
    ["intraday-opportunities", state ?? "ALL", currentSession] as const,
  opportunityContext: (id: number) => ["intraday-opportunity-context", id] as const,
};

export function useIntradayOpportunities(state?: string, currentSession = false) {
  const params = new URLSearchParams({ limit: "200" });
  if (state) params.set("state", state);
  if (currentSession) params.set("currentSession", "true");
  return useQuery({
    queryKey: keysIntraday.opportunities(state, currentSession),
    queryFn: ({ signal }) =>
      getJson(`/api/v1/opportunities/intraday?${params.toString()}`, IntradayOpportunities, { signal }),
    refetchInterval: 5_000,
    retry: false,
  });
}

export function useIntradayOpportunityContext(id: number | null) {
  return useQuery({
    queryKey: keysIntraday.opportunityContext(id ?? 0),
    queryFn: ({ signal }) =>
      getJson(`/api/v1/opportunities/intraday/${id}/context`, OpportunityContextBundle, { signal }),
    enabled: id !== null,
    staleTime: 30_000,
    retry: false,
  });
}

/** WebSocket, tick-reception and candle-persistence health; deliberately polled separately. */
export function useFeedMonitorStatus() {
  return useQuery({
    queryKey: ["marketdata", "feed-status"] as const,
    queryFn: ({ signal }) => getJson("/api/v1/marketdata/feed-status", FeedMonitorStatus, { signal }),
    refetchInterval: 3_000,
    retry: false,
  });
}

/** Broad OHLCV opportunity discovery; research candidates, not trade approvals. */
export function useDiscovery(limit = 30) {
  return useQuery({
    queryKey: ["discovery", limit] as const,
    queryFn: ({ signal }) => getJson(`/dev/discovery?limit=${limit}`, DiscoveryView, { signal }),
    refetchInterval: 5 * 60_000,
    retry: false,
  });
}

/**
 * Market overview from stored end-of-day candles (ADR 0070): indices, sectors, breadth, regime
 * conditions and a narrative computed in Java. The backend reuses a result for 10 minutes.
 */
export function useMarketOverview() {
  return useQuery({
    queryKey: ["market", "overview"] as const,
    queryFn: ({ signal }) => getJson("/api/v1/market/overview", MarketOverview, { signal }),
    refetchInterval: 300_000,
    retry: false,
  });
}

/** One share's overview: strategy results, combined and discovery scores, regime. */
export function useStockOverview(symbol: string) {
  return useQuery({
    queryKey: ["stock-overview", symbol] as const,
    queryFn: ({ signal }) =>
      getJson(`/api/v1/market/stocks/${encodeURIComponent(symbol)}/overview`, StockOverview, { signal }),
    enabled: symbol.length > 0,
    retry: false,
  });
}

/** Discovery candidates as cards with rank change, EOD price and tag evidence (ADR 0072). */
export function useOpportunityBoard() {
  return useQuery({
    queryKey: ["market", "opportunities"] as const,
    queryFn: ({ signal }) => getJson("/api/v1/market/opportunities", OpportunityBoard, { signal }),
    refetchInterval: 300_000,
    retry: false,
  });
}

/** Stored gate results per strategy and paper accounts against NIFTY (ADR 0073). */
export function useStrategyHealth() {
  return useQuery({
    queryKey: ["strategies", "health"] as const,
    queryFn: ({ signal }) => getJson("/api/v1/strategies/health", StrategyHealth, { signal }),
    refetchInterval: 300_000,
    retry: false,
  });
}

/** The copilot answers from a fact sheet built in Java; numbers are checked (ADR 0073, B-041). */
export function useCopilotAsk() {
  return useMutation({
    mutationFn: (question: string) =>
      getJson("/api/v1/copilot/ask", CopilotAnswer, {
        method: "POST",
        body: JSON.stringify({ question }),
        contentType: "application/json",
      }),
  });
}

/** The move watch (ADR 0077): end-of-day list of shares likely to move next session, either way. */
export function useMoveWatch(limit = 20) {
  return useQuery({
    queryKey: ["screener", "movers", limit] as const,
    queryFn: ({ signal }) => getJson(`/dev/screener/movers?limit=${limit}`, MoveWatch, { signal }),
    refetchInterval: 15 * 60_000,
    retry: false,
  });
}

// ---- Watchlists (ADR 0075): one per paper account. ----

const watchlistKey = (accountId: number) => ["paper", "watchlist", accountId] as const;

/** An account's watchlist with since-added moves, the radar's view and live prices when streaming. */
export function useWatchlist(accountId: number | undefined) {
  return useQuery(watchlistQuery(accountId));
}

/** Several accounts' watchlists at once; the same cache entries as {@link useWatchlist}. */
export function useWatchlists(accountIds: number[]) {
  return useQueries({ queries: accountIds.map((id) => watchlistQuery(id)) });
}

function watchlistQuery(accountId: number | undefined) {
  return queryOptions({
    queryKey: watchlistKey(accountId ?? 0),
    queryFn: ({ signal }) =>
      getJson(`${PAPER}/accounts/${String(accountId)}/watchlist`, Watchlist, { signal }),
    enabled: accountId !== undefined,
    refetchInterval: 30_000,
  });
}

export type WatchlistSource = "RADAR" | "STOCK_PAGE" | "OTHER";

export function useAddToWatchlist() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (p: { accountId: number; symbol: string; from: WatchlistSource; note?: string }) =>
      getJson(`${PAPER}/accounts/${String(p.accountId)}/watchlist/items`, WatchlistRow, {
        method: "POST",
        body: JSON.stringify({ symbol: p.symbol, from: p.from, note: p.note ?? null }),
        contentType: "application/json",
      }),
    // Settled, not only on success: a refusal (409 already listed, 404 not listed) means this
    // page's copy of the list is out of date, so read it again.
    onSettled: (_data, _error, p) => qc.invalidateQueries({ queryKey: watchlistKey(p.accountId) }),
  });
}

export function useRemoveFromWatchlist() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (p: { accountId: number; instrumentId: number }) =>
      getJson(
        `${PAPER}/accounts/${String(p.accountId)}/watchlist/items/${String(p.instrumentId)}`,
        NoContent,
        { method: "DELETE" },
      ),
    onSettled: (_data, _error, p) => qc.invalidateQueries({ queryKey: watchlistKey(p.accountId) }),
  });
}

// ---- Owner console (ADR 0076) ----

const OWNER = "/api/v1/owner";
const ownerKey = ["owner"] as const;

/** Every paper account with its autonomy switch, and the master switch. */
export function useOwnerConsole() {
  return useQuery({
    queryKey: [...ownerKey, "accounts"],
    queryFn: ({ signal }) => getJson(`${OWNER}/accounts`, OwnerConsole, { signal }),
    refetchInterval: 60_000,
  });
}

export function useAutonomyEvents() {
  return useQuery({
    queryKey: [...ownerKey, "events"],
    queryFn: ({ signal }) => getJson(`${OWNER}/autonomy/events`, AutonomyEvents, { signal }),
  });
}

/** Turns the master switch (accountId undefined) or one account's switch on or off. */
export function useSetAutonomy() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (p: { accountId?: number; enabled: boolean; note?: string }) =>
      getJson(
        p.accountId === undefined ? `${OWNER}/autonomy` : `${OWNER}/accounts/${String(p.accountId)}/autonomy`,
        AutonomySwitch,
        {
          method: "POST",
          body: JSON.stringify({ enabled: p.enabled, note: p.note ?? null }),
          contentType: "application/json",
        },
      ),
    retry: false,
    onSettled: () => qc.invalidateQueries({ queryKey: ownerKey }),
  });
}

// ---- Jobs dashboard (ADR 0080): one read model, computed in Java ----

export const jobsDashboardKey = ["jobs", "dashboard"] as const;

export type JobHistoryQuery = { job: string; from: string; to: string; outcome: string; limit: number };

/** One job's recorded runs and audited actions between two IST dates (both included). */
export function useJobHistory(v: JobHistoryQuery) {
  const query = new URLSearchParams({ from: v.from, to: v.to, limit: String(v.limit) });
  if (v.outcome) query.set("outcome", v.outcome);
  return useQuery({
    queryKey: [...jobsDashboardKey, "history", v],
    queryFn: ({ signal }) =>
      getJson(`/api/v1/jobs/${encodeURIComponent(v.job)}/history?${query.toString()}`, JobHistory, {
        signal,
      }),
    enabled: v.job !== "" && v.from !== "" && v.to !== "" && v.from <= v.to,
    placeholderData: (old) => (old?.history.job === v.job ? old : undefined),
    refetchInterval: 30_000,
    retry: false,
  });
}

/** Runs a job again for past IST dates. The server says what it did, or why it cannot. */
export function useRerunJob() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: (v: { job: string; from: string; to: string }) =>
      getJson(`/api/v1/jobs/${encodeURIComponent(v.job)}/rerun`, z.object({ message: z.string() }), {
        method: "POST",
        body: JSON.stringify({ from: v.from, to: v.to }),
      }),
    onSuccess: () => client.invalidateQueries({ queryKey: jobsDashboardKey }),
  });
}

/**
 * Every job in one read model. Polls every 5 s while anything runs (a job, an execution job or an
 * open backfill), otherwise every 30 s (ADR 0080: polling, not SSE).
 */
export function useJobsDashboard() {
  return useQuery({
    queryKey: jobsDashboardKey,
    queryFn: ({ signal }) => getJson("/api/v1/jobs/dashboard", JobsDashboard, { signal }),
    refetchInterval: (q) => {
      const d = q.state.data;
      const busy =
        d?.jobs.some((j) => j.status === "RUNNING") === true ||
        d?.executions.some((e) => e.cancellable) === true;
      return busy ? 5_000 : 30_000;
    },
  });
}

/** Starts whatever the job owes in the background (202); the dashboard shows the outcome. */
/** The Operations Center (ADR 0082); faster while something runs. */
export function useOperationsOverview() {
  return useQuery({
    queryKey: ["operations", "overview"] as const,
    queryFn: ({ signal }) => getJson("/api/v1/operations/overview", OperationsOverview, { signal }),
    refetchInterval: (q) => ((q.state.data?.counts.runningNow ?? 0) > 0 ? 10_000 : 30_000),
  });
}

export function useRunJobNow() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (job: string) =>
      getJson(`/api/v1/jobs/${encodeURIComponent(job)}/run`, JobStarted, { method: "POST" }),
    onSettled: () =>
      Promise.all([
        qc.invalidateQueries({ queryKey: jobsDashboardKey }),
        qc.invalidateQueries({ queryKey: ["operations"] }),
      ]),
  });
}

export function useCancelBackfillRequest() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (id: number) => getJson(`/api/v1/jobs/backfills/${id}/cancel`, NoContent, { method: "POST" }),
    onSettled: () => qc.invalidateQueries({ queryKey: jobsDashboardKey }),
  });
}

/** Cooperative: the job stops at its next progress report. */
export function useCancelExecution() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (id: string) =>
      getJson(`/api/v1/jobs/executions/${encodeURIComponent(id)}/cancel`, ExecutionCancelRequested, {
        method: "POST",
      }),
    onSettled: () => qc.invalidateQueries({ queryKey: jobsDashboardKey }),
  });
}

/** "Explain" on a job: the model reads a fact sheet built in Java; text only (ADR 0082). */
export function useOpsExplain() {
  return useMutation({
    mutationFn: (job: string) =>
      getJson("/api/v1/operations/explain", OpsAnswer, {
        method: "POST",
        body: JSON.stringify({ job }),
        contentType: "application/json",
      }),
  });
}

/** The ops copilot: answers about operations from the same kind of fact sheet; text only. */
export function useOpsAsk() {
  return useMutation({
    mutationFn: (question: string) =>
      getJson("/api/v1/operations/ask", OpsAnswer, {
        method: "POST",
        body: JSON.stringify({ question }),
        contentType: "application/json",
      }),
  });
}

// ---- Sign-in (ADR 0079) ----

export const authKeys = { me: ["auth", "me"] as const };

/** The signed-in user; a 401 means nobody is signed in (the sign-in gate shows the sign-in page). */
export function useMe() {
  return useQuery({
    queryKey: authKeys.me,
    queryFn: ({ signal }) => getJson("/api/v1/auth/me", Me, { signal }),
    retry: false,
    staleTime: 60_000,
  });
}

export function useSignIn() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { username: string; password: string }) => signIn(v.username, v.password),
    // Everything cached belongs to the previous session: reset it, which also refetches "me".
    onSuccess: () => qc.resetQueries(),
  });
}

export function useSignOut() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: () => getJson("/api/v1/auth/logout", z.unknown(), { method: "POST" }),
    onSettled: () => qc.resetQueries(),
  });
}

export function useChangePassword() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { currentPassword: string; newPassword: string }) =>
      getJson("/api/v1/auth/password", z.unknown(), {
        method: "POST",
        contentType: "application/json",
        body: JSON.stringify(v),
      }),
    onSuccess: () => qc.invalidateQueries({ queryKey: authKeys.me }),
  });
}

// ---- Users, holders and notifications (ADR 0079 slice 2) ----

export function useOwnerUsers() {
  return useQuery({
    queryKey: [...ownerKey, "users"],
    queryFn: ({ signal }) => getJson(`${OWNER}/users`, OwnerUsers, { signal }),
  });
}

const postJson = <S extends z.ZodType>(path: string, schema: S, body: unknown) =>
  getJson(path, schema, { method: "POST", body: JSON.stringify(body), contentType: "application/json" });

/** Creates a user; the response carries the one-time password, shown once. */
export function useCreateUser() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { username: string; displayName: string; role: "OWNER" | "ACCOUNT_USER" }) =>
      postJson(`${OWNER}/users`, UserWithPassword, v),
    retry: false,
    onSettled: () => qc.invalidateQueries({ queryKey: ownerKey }),
  });
}

export function useResetPassword() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (userId: number) =>
      postJson(`${OWNER}/users/${String(userId)}/password-reset`, UserWithPassword, {}),
    retry: false,
    onSettled: () => qc.invalidateQueries({ queryKey: ownerKey }),
  });
}

export function useSetUserActive() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { userId: number; active: boolean }) =>
      postJson(`${OWNER}/users/${String(v.userId)}/status`, OwnerUser, { active: v.active }),
    retry: false,
    onSettled: () => qc.invalidateQueries({ queryKey: ownerKey }),
  });
}

/** Assigns an account to a user, or back to the platform with userId null. */
export function useSetHolder() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { accountId: number; userId: number | null }) =>
      postJson(`${OWNER}/accounts/${String(v.accountId)}/holder`, z.unknown(), { userId: v.userId }),
    retry: false,
    onSettled: () => qc.invalidateQueries({ queryKey: ownerKey }),
  });
}

export const notificationsKey = ["notifications"] as const;

export function useNotifications() {
  return useQuery({
    queryKey: notificationsKey,
    queryFn: ({ signal }) => getJson("/api/v1/notifications", Inbox, { signal }),
    refetchInterval: 5_000,
  });
}

export function useMarkNotificationsRead() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (id?: number) =>
      postJson(
        id === undefined ? "/api/v1/notifications/read-all" : `/api/v1/notifications/${String(id)}/read`,
        z.unknown(),
        {},
      ),
    onSettled: () => qc.invalidateQueries({ queryKey: notificationsKey }),
  });
}

export function useAccountAutonomy(accountId: number | undefined) {
  return useQuery({
    queryKey: ["paper", "autonomy", accountId],
    queryFn: ({ signal }) =>
      getJson(`/api/v1/paper/accounts/${String(accountId)}/autonomy`, AccountAutonomy, { signal }),
    enabled: accountId !== undefined,
  });
}

export function useSetAccountAutonomy() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { accountId: number; enabled: boolean }) =>
      postJson(`/api/v1/paper/accounts/${String(v.accountId)}/autonomy`, AccountAutonomy, {
        enabled: v.enabled,
      }),
    retry: false,
    onSettled: async () => {
      await qc.invalidateQueries({ queryKey: ["paper", "autonomy"] });
      await qc.invalidateQueries({ queryKey: ownerKey });
    },
  });
}

// ---- Audit log (ADR 0079 slice 3) ----

/** The owner's view of the audit log, newest first. */
export function useOwnerAudit(limit = 100) {
  return useQuery({
    queryKey: [...ownerKey, "audit", limit],
    queryFn: ({ signal }) => getJson(`${OWNER}/audit?limit=${String(limit)}`, AuditEntries, { signal }),
  });
}

/** Everything recorded about one account, for its holder and the owner. */
export function useAccountHistory(accountId: number | undefined) {
  return useQuery({
    queryKey: ["paper", "history", accountId],
    queryFn: ({ signal }) =>
      getJson(`/api/v1/paper/accounts/${String(accountId)}/history?limit=30`, AuditEntries, { signal }),
    enabled: accountId !== undefined,
  });
}

export function usePaperSessionActivity(accountId: number, session: string) {
  return useQuery({
    queryKey: ["paper", "activity", accountId, session],
    queryFn: ({ signal }) =>
      getJson(
        `${PAPER}/accounts/${String(accountId)}/activity?session=${encodeURIComponent(session)}`,
        PaperSessionActivity,
        { signal },
      ),
    refetchInterval: 5_000,
  });
}

// ---- Account lifecycle (ADR 0079 slice 4) ----

/** Pause, resume or close an account; 409 for a transition that is not allowed. */
export function useSetAccountStatus() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { accountId: number; status: AccountStatus; note?: string }) =>
      postJson(`/api/v1/paper/accounts/${String(v.accountId)}/status`, PaperAccount, {
        status: v.status,
        note: v.note,
      }),
    retry: false,
    onSettled: async () => {
      await qc.invalidateQueries({ queryKey: ["paper"] });
      await qc.invalidateQueries({ queryKey: ownerKey });
    },
  });
}

// ---- Account settings versions (ADR 0079 slice 5) ----

export function useAccountSettings(accountId: number | undefined) {
  return useQuery({
    queryKey: ["paper", "settings", accountId ?? 0] as const,
    queryFn: ({ signal }) =>
      getJson(`/api/v1/paper/accounts/${String(accountId)}/settings`, SettingsView, { signal }),
    enabled: accountId !== undefined,
  });
}

/** A new settings version, effective from the next trading session. */
export function useEditAccountSettings() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { accountId: number; edit: SettingsEdit }) =>
      postJson(`/api/v1/paper/accounts/${String(v.accountId)}/settings`, SettingsVersion, v.edit),
    retry: false,
    onSuccess: async () => {
      await qc.invalidateQueries({ queryKey: ["paper"] });
    },
  });
}

// ---- Clone with changes (ADR 0079 slice 6) ----

export type CloneRequest = {
  name: string;
  capital?: number;
  changes?: Omit<SettingsEdit, "reason"> & { reason?: string };
};

/** Owner only: a new account from another's current settings with some changed. */
export function useCloneAccount() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { accountId: number; request: CloneRequest }) =>
      postJson(`/api/v1/paper/accounts/${String(v.accountId)}/clone`, PaperAccount, v.request),
    retry: false,
    onSuccess: async () => {
      await qc.invalidateQueries({ queryKey: ["paper"] });
      await qc.invalidateQueries({ queryKey: ownerKey });
    },
  });
}

// ---- Manual paper buys (ADR 0081): paper only, never a broker order ----

/** What a manual paper BUY would be in one account: size, stop, fill date, blockers, warnings. */
export function useManualBuyPreview(accountId: number | null, symbol: string) {
  return useQuery({
    queryKey: ["paper", "manual-buy", accountId, symbol] as const,
    queryFn: ({ signal }) =>
      getJson(
        `${PAPER}/accounts/${String(accountId)}/manual-buy?symbol=${encodeURIComponent(symbol)}`,
        ManualBuyPreview,
        { signal },
      ),
    enabled: accountId !== null && symbol.length > 0,
    staleTime: 0,
    retry: false,
  });
}

export function usePlaceManualBuy() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { accountId: number; symbol: string; quantity: number; limitPrice: number | null }) =>
      getJson(`${PAPER}/accounts/${String(v.accountId)}/manual-buy`, PaperOrder, {
        method: "POST",
        contentType: "application/json",
        body: JSON.stringify({
          symbol: v.symbol,
          quantity: v.quantity,
          limitPrice: v.limitPrice,
          note: null,
        }),
      }),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.paper }),
  });
}

/** A screen's shortlist next to the Radar for the latest stored Radar session (read-only). */
export function useScreenVsRadar(screen: string) {
  return useQuery({
    queryKey: ["market", "screen-vs-radar", screen] as const,
    queryFn: ({ signal }) =>
      getJson(`/api/v1/market/screen-vs-radar?screen=${encodeURIComponent(screen)}`, ScreenRadarComparison, {
        signal,
      }),
    staleTime: 300_000,
    retry: false,
  });
}

/** State of the Omega link (owner only). */
export function useOmegaLinkStatus() {
  return useQuery({
    queryKey: ["omega-link", "status"] as const,
    queryFn: ({ signal }) => getJson("/api/v1/owner/omega-link/status", OmegaLinkStatus, { signal }),
    refetchInterval: 30_000,
    retry: false,
  });
}

/** What Omega recommended or declined to recommend, newest first (owner only). */
export function useOmegaRecommendations(enabled: boolean) {
  return useQuery({
    queryKey: ["omega-link", "recommendations"] as const,
    queryFn: ({ signal }) =>
      getJson("/api/v1/owner/omega-link/recommendations?limit=50", z.array(OmegaRecommendation), { signal }),
    enabled,
    refetchInterval: 30_000,
    retry: false,
  });
}

/** Every message about one recommendation, both ways (owner only). */
export function useOmegaTrace(id: string | null) {
  return useQuery({
    queryKey: ["omega-link", "trace", id] as const,
    queryFn: ({ signal }) =>
      getJson(`/api/v1/owner/omega-link/trace/${encodeURIComponent(id ?? "")}`, z.array(OmegaTraceRow), {
        signal,
      }),
    enabled: id !== null,
    retry: false,
  });
}

export function useIntelligenceLatency() {
  return useQuery({
    queryKey: ["operations", "intelligence-latency"],
    queryFn: ({ signal }) =>
      getJson("/api/v1/operations/intelligence/latency", IntelligenceLatency, { signal }),
    refetchInterval: 30_000,
  });
}

const publicationPath = "/api/v1/operations/intelligence/publication";
const availabilityPath = "/api/v1/operations/intelligence/availability";
const availabilityKey = ["operations", "source-availability"] as const;
const availabilityCandidates = z.array(
  z.object({
    traceId: z.string(),
    title: z.string(),
    source: z.string(),
    sourceUrl: z.url({ protocol: /^https?$/ }),
    reportedPublication: z.string().nullable(),
    firstSeen: z.string(),
    rawPublicationTime: z.string().nullable(),
  }),
);

export function useSourceAvailability() {
  const client = useQueryClient();
  const pending = useQuery({
    queryKey: availabilityKey,
    queryFn: ({ signal }) => getJson(`${availabilityPath}/pending`, availabilityCandidates, { signal }),
  });
  const verify = useMutation({
    mutationFn: ({
      traceId,
      ...body
    }: {
      traceId: string;
      availableAt: string;
      evidenceUrl: string;
      reason: string;
    }) =>
      getJson(
        `${availabilityPath}/${encodeURIComponent(traceId)}/verify`,
        z.object({ revisedTraceId: z.string(), assessment: z.object({ stage: z.string() }) }),
        { method: "POST", contentType: "application/json", body: JSON.stringify(body) },
      ),
    onSuccess: () => client.invalidateQueries({ queryKey: availabilityKey }),
  });
  return { pending, verify };
}
const instrumentNews = z.object({
  configured: z.boolean(),
  observedAt: z.string().nullable(),
  stories: z.array(
    z.object({
      headline: z.string(),
      sourceUrl: z.url({ protocol: /^https$/ }),
      publisherTime: z.string().nullable(),
      instrumentKeys: z.array(z.string()),
    }),
  ),
});

export function useInstrumentNews() {
  return useQuery({
    queryKey: ["operations", "instrument-news"],
    queryFn: ({ signal }) =>
      getJson("/api/v1/operations/intelligence/instrument-news", instrumentNews, { signal }),
    refetchInterval: (query) => (query.state.data?.configured === false ? false : 30_000),
  });
}
const feedInventory = z.array(
  z.object({
    id: z.string(),
    name: z.string(),
    type: z.string(),
    region: z.string(),
    readiness: z.string(),
    health: z.string(),
    controllable: z.boolean(),
    enabled: z.boolean().nullable(),
    intervalMinutes: z.number().nullable(),
    lastAttempt: z.string().nullable(),
    lastSuccess: z.string().nullable(),
    retryAt: z.string().nullable(),
    lastEventSeen: z.string().nullable(),
    latestAvailableAt: z.string().nullable(),
    observedCount: z.number().nullable(),
    newCount: z.number().nullable(),
    storedCount: z.number(),
    quarantinedCount: z.number(),
    sourceReference: z.url({ protocol: /^https$/ }),
  }),
);

const feedPath = "/api/v1/operations/intelligence/feeds";
const feedsKey = ["operations", "intelligence-feeds"] as const;
type FeedAction = { id: string; settings?: { enabled: boolean; intervalMinutes: number } };
export function useIntelligenceFeeds() {
  const client = useQueryClient();
  const inventory = useQuery({
    queryKey: feedsKey,
    queryFn: ({ signal }) => getJson(feedPath, feedInventory, { signal }),
    refetchInterval: 30_000,
  });
  const action = useMutation({
    mutationFn: ({ id, settings }: FeedAction) =>
      getJson(
        `${feedPath}/${encodeURIComponent(id)}/${settings ? "settings" : "poll"}`,
        feedInventory.element,
        {
          method: "POST",
          ...(settings ? { contentType: "application/json", body: JSON.stringify(settings) } : {}),
        },
      ),
    onSettled: () => client.invalidateQueries({ queryKey: feedsKey }),
  });
  return { inventory, action };
}
const indiaCpi = z.object({
  period: z.string(),
  index: z.number(),
  inflationPercent: z.number().nullable(),
  observedAt: z.string(),
  attribution: z.string(),
  sourceUrl: z.url({ protocol: /^https?$/ }),
});

export function useIndiaCpi() {
  return useMutation({
    mutationFn: (period: string) =>
      getJson(
        `/api/v1/operations/intelligence/macro/india-cpi?period=${encodeURIComponent(period)}`,
        indiaCpi,
      ),
  });
}
const operatorReviewPath = "/api/v1/operations/intelligence/operator-reviews";
const operatorReviewDecision = z.enum(["APPROVED", "REJECTED", "RETURNED"]);
const operatorReviewDraft = z.object({
  traceId: z.string(),
  draftVersion: z.string(),
  reviewer: z.string().nullable(),
  decision: operatorReviewDecision.nullable(),
  decisionReason: z.string().nullable(),
  completedAt: z.string().nullable(),
  decidedAt: z.string().nullable(),
  canReturn: z.boolean(),
  flag: z.string().nullable(),
  summary: z.string().nullable(),
  source: z.string(),
  sourceUrl: z.url({ protocol: /^https?$/ }),
  publishedAt: z.string().nullable(),
  availableAt: z.string().nullable(),
});
export type OperatorReviewDraft = z.infer<typeof operatorReviewDraft>;
export type OperatorReviewDecision = z.infer<typeof operatorReviewDecision>;
const operatorReviewKey = ["operations", "specialist-review"] as const;

export function useOperatorReviewQueue() {
  const client = useQueryClient();
  const queue = useQuery({
    queryKey: operatorReviewKey,
    queryFn: ({ signal }) =>
      getJson(
        operatorReviewPath,
        z.object({
          viewer: z.string(),
          drafts: z.array(operatorReviewDraft),
        }),
        { signal },
      ),
    refetchInterval: 30_000,
  });
  const action = useMutation({
    mutationFn: ({
      draft,
      decision,
      reason,
    }: {
      draft: OperatorReviewDraft;
      decision?: OperatorReviewDecision;
      reason?: string;
    }) =>
      getJson(
        `${operatorReviewPath}/${encodeURIComponent(draft.traceId)}/${decision ? "decision" : "claim"}`,
        operatorReviewDraft,
        {
          method: "POST",
          contentType: "application/json",
          body: JSON.stringify({ draftVersion: draft.draftVersion, decision, reason }),
        },
      ),
    onSettled: () => client.invalidateQueries({ queryKey: operatorReviewKey }),
  });
  const reprocess = useMutation({
    mutationFn: (traceId: string) =>
      getJson(
        `/api/v1/operations/intelligence/assessments/${encodeURIComponent(traceId)}/shadow`,
        z.object({ state: z.string() }),
        { method: "POST" },
      ),
    onSettled: () => client.invalidateQueries({ queryKey: operatorReviewKey }),
  });
  return { queue, action, reprocess };
}
const publicationMode = z.object({ mode: z.enum(["STRICT", "PROVISIONAL"]) });
const publicationPreviews = z.array(
  z.object({
    traceId: z.string(),
    source: z.string(),
    sourceUrl: z.url({ protocol: /^https?$/ }),
    eventType: z.string(),
    publishedAt: z.string().nullable(),
    sourceAvailableAt: z.string(),
  }),
);
const publicationKey = ["operations", "intelligence-publication"] as const;

export function useIntelligencePublication() {
  const client = useQueryClient();
  const mode = useQuery({
    queryKey: publicationKey,
    queryFn: ({ signal }) => getJson(publicationPath, publicationMode, { signal }),
    refetchInterval: 30_000,
  });
  const previews = useQuery({
    queryKey: [...publicationKey, "previews"],
    queryFn: ({ signal }) => getJson(`${publicationPath}/previews`, publicationPreviews, { signal }),
    enabled: mode.data?.mode === "PROVISIONAL",
    refetchInterval: 30_000,
  });
  const update = useMutation({
    mutationFn: (next: z.infer<typeof publicationMode>["mode"]) =>
      getJson(publicationPath, publicationMode, {
        method: "POST",
        contentType: "application/json",
        body: JSON.stringify({ mode: next }),
      }),
    onSuccess: async (saved) => {
      client.setQueryData(publicationKey, saved);
      await client.invalidateQueries({ queryKey: publicationKey });
    },
  });
  return { mode, previews, update };
}
const validationPath = "/api/v1/operations/intelligence/specialist-validation";
const validationKey = ["operations", "specialist-validation"] as const;
const validationStatus = z.object({
  setting: z.object({
    enabled: z.boolean(),
    changedAt: z.string().nullable(),
    changedBy: z.string().nullable(),
  }),
  available: z.boolean(),
  workload: z.object({ queued: z.number(), inFlight: z.number() }),
});

export function useSpecialistValidation() {
  const client = useQueryClient();
  const status = useQuery({
    queryKey: validationKey,
    queryFn: ({ signal }) => getJson(validationPath, validationStatus, { signal }),
    refetchInterval: 15_000,
  });
  const update = useMutation({
    mutationFn: (enabled: boolean) =>
      getJson(validationPath, validationStatus, {
        method: "POST",
        contentType: "application/json",
        body: JSON.stringify({ enabled }),
      }),
    onSuccess: (saved) => client.setQueryData(validationKey, saved),
    onSettled: () => client.invalidateQueries({ queryKey: validationKey }),
  });
  return { status, update };
}
const releasePath = `${publicationPath}/validated`;
const releaseKey = ["operations", "validated-intelligence-releases"] as const;
const validatedRelease = z.object({
  traceId: z.uuid(),
  draftVersion: z.uuid(),
  summary: z.string(),
  releasedAt: z.string(),
  releaseMode: z.enum(["STRICT", "PROVISIONAL"]),
  independentUrl: z.url({ protocol: /^https$/ }),
  qualificationVersion: z.string(),
});

export function useValidatedIntelligenceReleases(traceId?: string) {
  const client = useQueryClient();
  const recent = useQuery({
    queryKey: releaseKey,
    queryFn: ({ signal }) => getJson(releasePath, z.array(validatedRelease), { signal }),
    refetchInterval: 30_000,
    enabled: traceId === undefined,
  });
  const release = useMutation({
    mutationFn: ({ trace, version }: { trace: string; version: string }) =>
      getJson(
        `${releasePath}/${encodeURIComponent(trace)}/${encodeURIComponent(version)}`,
        validatedRelease,
        {
          method: "POST",
        },
      ),
    onSettled: async () => {
      await Promise.all([
        client.invalidateQueries({ queryKey: releaseKey }),
        client.invalidateQueries({ queryKey: ["intelligence-trace", traceId] }),
        client.invalidateQueries({ queryKey: ["intelligence-traces"] }),
        client.invalidateQueries({ queryKey: publicationKey }),
      ]);
    },
  });
  return { recent, release };
}

const OMEGA = `${OWNER}/omega`;

/** Runner readiness from its signed heartbeat, refreshed every 30 seconds. */
export function useOmegaHealth() {
  return useQuery({
    queryKey: [...ownerKey, "omega", "health"],
    queryFn: ({ signal }) => getJson(`${OMEGA}/health`, OmegaHealth, { signal }),
    refetchInterval: 30_000,
  });
}

/** Submits one synthetic run. The backend allowlists the experiment and bounds every parameter. */
export function useOmegaSubmit() {
  return useMutation({
    mutationFn: (v: {
      experiment: string;
      delta: string;
      sigma: string;
      alpha: string;
      target: string;
      direction: string;
      maxN: number;
    }) => postJson(`${OMEGA}/runs`, OmegaReceipt, v),
    retry: false,
  });
}

/** States the backend reports before a run is decided: QUEUED at submit, SUBMITTING during recovery. */
export const OMEGA_IN_FLIGHT = new Set(["QUEUED", "ACCEPTED", "SUBMITTING", "RUNNING"]);
/** States that can clear on their own (a result still being written or checked). Polling stops after a bound. */
const OMEGA_RECOVERABLE = new Set(["INVALID", "UNAVAILABLE"]);
const OMEGA_MAX_RECOVERABLE_POLLS = 10;

/** One run's state. Polls every 3 seconds while the run is in flight, then stops. */
export function useOmegaRun(runId: string | null) {
  return useQuery({
    enabled: runId !== null,
    queryKey: [...ownerKey, "omega", "run", runId],
    queryFn: ({ signal }) => getJson(`${OMEGA}/runs/${String(runId)}`, OmegaRunStatus, { signal }),
    refetchInterval: (q) => {
      const state = q.state.data?.state;
      if (state === undefined) return 3_000;
      if (OMEGA_IN_FLIGHT.has(state)) return 3_000;
      if (OMEGA_RECOVERABLE.has(state) && q.state.dataUpdateCount < OMEGA_MAX_RECOVERABLE_POLLS) {
        return 3_000;
      }
      return false;
    },
  });
}
