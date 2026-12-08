import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import {
  Activity,
  ArrowLeft,
  ArrowRight,
  CalendarDays,
  ChartNoAxesCombined,
  Layers,
  Target,
  Zap,
} from "lucide-react";
import { z } from "zod";
import { getJson } from "@/api/client";
import { useCandles, useMarketOverview, useNotifications, useStrategyHealth } from "@/api/queries";
import { useInstrumentInterest, useRealtimePrice } from "@/features/realtime/realtime-context";
import { RealtimePriceLabel } from "@/features/realtime/RealtimePriceLabel";
import { formatPrice } from "@/lib/format";
import { istWhen } from "./jobs-format";
import { WatchlistToggle } from "./WatchlistToggle";
import "./recommendation-workspace.css";

const states = ["ALL", "PUBLISHED", "TRIGGERED", "INVALIDATED", "EXPIRED", "WITHDRAWN", "STALE"] as const;
const rowsSchema = z.array(
  z.object({
    id: z.number(),
    revision: z.number(),
    instrumentId: z.number(),
    symbol: z.string(),
    strategy: z.string(),
    version: z.string(),
    state: z.string(),
    rank: z.number().nullable(),
    signalSession: z.string(),
    firstPublishedAt: z.string(),
    publishedAt: z.string(),
    validUntil: z.string(),
    planRevision: z.number(),
    planJson: z.string().nullable(),
    targetPricesJson: z.string(),
    warningsJson: z.string(),
  }),
);
type Recommendation = z.infer<typeof rowsSchema>[number];
type View = "radar" | "all" | "lifecycle" | "analysis";
const price = z.union([z.number(), z.string()]).transform(Number).refine(Number.isFinite);
const planSchema = z.object({
  entry: z.union([
    price,
    z.object({ trigger: price, maxPrice: price.optional(), type: z.string().optional() }),
  ]),
  stop: price,
  maxEntry: price.optional(),
  maxHoldSessions: z.number().optional(),
  ruleScore: z.number().optional(),
  stopReason: z.string().optional(),
  invalidation: z
    .union([price, z.object({ level: price.optional(), reason: z.string().optional() })])
    .optional(),
});

function parse(value: string | null): unknown {
  try {
    return value === null ? null : JSON.parse(value);
  } catch {
    return null;
  }
}

function tradePlan(row: Recommendation) {
  const result = planSchema.safeParse(parse(row.planJson));
  const targets = z.array(price).safeParse(parse(row.targetPricesJson));
  const warnings = z.array(z.string()).safeParse(parse(row.warningsJson));
  const plan = result.success ? result.data : undefined;
  return {
    entry: plan && (typeof plan.entry === "number" ? plan.entry : plan.entry.trigger),
    cap: plan && (typeof plan.entry === "number" ? plan.maxEntry : plan.entry.maxPrice),
    nextOpen: typeof plan?.entry === "object" && plan.entry.type === "NEXT_OPEN",
    stop: plan?.stop,
    stopReason: plan?.stopReason,
    hold: plan?.maxHoldSessions,
    score: plan?.ruleScore,
    invalidation: typeof plan?.invalidation === "number" ? plan.invalidation : plan?.invalidation?.level,
    invalidationReason: typeof plan?.invalidation === "object" ? plan.invalidation.reason : undefined,
    targets: targets.success ? targets.data : [],
    warnings: warnings.success ? warnings.data : null,
  };
}

const stateLabel = (state: string) =>
  state === "PUBLISHED" ? "Active" : state === "ALL" ? "All" : state.toLowerCase();
const money = (value: number | undefined) => (value === undefined ? "Not recorded" : formatPrice(value));

function Status({ state }: { state: string }) {
  return <span className={`rw-state rw-${state.toLowerCase()}`}>{stateLabel(state)}</span>;
}

function Quote({ row }: { row: Recommendation }) {
  const quote = useRealtimePrice(row.instrumentId);
  return quote && quote.price !== null ? (
    <RealtimePriceLabel instrumentId={row.instrumentId} />
  ) : (
    <small className="rw-muted">Price unavailable</small>
  );
}

const revisionSchema = z.array(
  z.object({
    revision: z.number(),
    state: z.string(),
    reason: z.string(),
    publishedAt: z.string(),
    observedAt: z.string(),
    marketEvidenceId: z.number().nullable(),
  }),
);
const traceSchema = z.object({
  evaluationJson: z.string(),
  runJson: z.string(),
  strategyJson: z.string(),
  marketEvidenceJson: z.string().nullable(),
});

function Evidence({ row }: { row: Recommendation }) {
  const history = useQuery({
    queryKey: ["recommendation-history", row.id, "workspace"],
    queryFn: ({ signal }) =>
      getJson(`/api/v1/recommendations/${String(row.id)}/history`, revisionSchema, { signal }),
    refetchInterval: 5000,
  });
  const trace = useQuery({
    queryKey: ["recommendation-history", row.id, row.revision, "workspace-trace"],
    queryFn: ({ signal }) =>
      getJson(
        `/api/v1/recommendations/${String(row.id)}/revisions/${String(row.revision)}/trace`,
        traceSchema,
        { signal },
      ),
  });
  const original = useQuery({
    queryKey: ["recommendation-history", row.id, 1, "workspace-trace"],
    queryFn: ({ signal }) =>
      getJson(`/api/v1/recommendations/${String(row.id)}/revisions/1/trace`, traceSchema, { signal }),
    enabled: row.planRevision > 1,
  });
  const initialEvaluation = z
    .object({ trade_plan: planSchema })
    .safeParse(parse(original.data?.evaluationJson ?? null));
  const current = tradePlan(row);
  const initial = initialEvaluation.success ? initialEvaluation.data.trade_plan : undefined;
  const entry = initial && (typeof initial.entry === "number" ? initial.entry : initial.entry.trigger);
  const cap = initial && (typeof initial.entry === "number" ? initial.maxEntry : initial.entry.maxPrice);
  const evaluation = z
    .object({ explanation: z.string().optional() })
    .safeParse(parse(trace.data?.evaluationJson ?? null));
  return (
    <div className="rw-evidence">
      {row.planRevision > 1 && (
        <section className="rw-card rw-comparison">
          <h3>Original vs latest published trade plan</h3>
          {original.isPending && <p>Loading original plan…</p>}
          {original.isError && <p role="alert">Original plan unavailable.</p>}
          {initial && (
            <div className="rw-table-scroll">
              <table>
                <thead>
                  <tr>
                    <th>Level</th>
                    <th>Revision 1</th>
                    <th>Revision {row.planRevision}</th>
                  </tr>
                </thead>
                <tbody>
                  <tr>
                    <td>Entry reference</td>
                    <td>{money(entry)}</td>
                    <td>{money(current.entry)}</td>
                  </tr>
                  <tr>
                    <td>Maximum entry</td>
                    <td>{money(cap)}</td>
                    <td>{money(current.cap)}</td>
                  </tr>
                  <tr>
                    <td>Stop-loss</td>
                    <td>{money(initial.stop)}</td>
                    <td>{money(current.stop)}</td>
                  </tr>
                </tbody>
              </table>
            </div>
          )}
          {original.isSuccess && !initial && <p>Original plan evidence could not be decoded.</p>}
          <small>Recorded prices only. A revision is not an execution or fill.</small>
        </section>
      )}
      <section className="rw-card">
        <h3>Rationale & decision evidence</h3>
        {trace.isPending && <p>Loading evidence…</p>}
        {trace.isError && <p role="alert">Decision evidence unavailable.</p>}
        {evaluation.success && evaluation.data.explanation && <p>{evaluation.data.explanation}</p>}
        {trace.data && (
          <details>
            <summary>Inspect stored evaluation and market evidence</summary>
            <pre>{JSON.stringify(parse(trace.data.evaluationJson), null, 2)}</pre>
            <pre>{JSON.stringify(parse(trace.data.marketEvidenceJson), null, 2)}</pre>
          </details>
        )}
      </section>
      <section className="rw-card">
        <h3>Recommendation timeline</h3>
        {history.isPending && <p>Loading history…</p>}
        {history.isError && <p role="alert">Revision history unavailable.</p>}
        {history.data?.map((rev) => (
          <div className="rw-timeline" key={rev.revision}>
            <Status state={rev.state} />
            <b>
              Revision {rev.revision} · {rev.reason.replaceAll("_", " ")}
            </b>
            <small>{istWhen(rev.publishedAt)}</small>
            {rev.marketEvidenceId !== null && <small>Market evidence #{rev.marketEvidenceId}</small>}
          </div>
        ))}
        <a href={`/v2/alerts?recommendation=${String(row.id)}`}>
          Open alerts and complete decision trace <ArrowRight size={14} />
        </a>
      </section>
    </div>
  );
}

function PriceChart({ row }: { row: Recommendation }) {
  const [days, setDays] = useState(90);
  const start = new Date(row.signalSession + "T00:00:00Z");
  start.setUTCDate(start.getUTCDate() - days);
  const candles = useCandles(row.symbol, start.toISOString().slice(0, 10), row.signalSession);
  const bars = candles.data ?? [];
  const low = Math.min(...bars.map((bar) => bar.low));
  const high = Math.max(...bars.map((bar) => bar.high));
  const y = (value: number) => 12 + ((high - value) / Math.max(high - low, 0.0001)) * 130;
  const width = 320 / Math.max(1, bars.length);
  return (
    <section className="rw-chart">
      <div className="rw-toolbar">
        <b>Stored daily price history</b>
        <div className="rw-pills" role="group" aria-label="Chart lookback">
          {[30, 90, 180].map((n) => (
            <button
              key={n}
              type="button"
              aria-pressed={days === n}
              onClick={() => {
                setDays(n);
              }}
            >
              {n === 30 ? "1M" : n === 90 ? "3M" : "6M"}
            </button>
          ))}
        </div>
      </div>
      {candles.isPending && <p>Loading candles…</p>}
      {candles.isError && <p role="alert">Stored candle history unavailable.</p>}
      {candles.isSuccess && bars.length === 0 && <p>No daily candles recorded for this range.</p>}
      {bars.length > 0 && (
        <svg viewBox="0 0 380 170" role="img" aria-label="Stored daily candlestick chart">
          {[12, 55, 98, 142].map((line) => (
            <line key={line} x1="0" x2="320" y1={line} y2={line} stroke="#20314e" />
          ))}
          {bars.map((bar, index) => {
            const x = index * width + width / 2;
            const color = bar.close >= bar.open ? "#13dba5" : "#ff637f";
            return (
              <g key={bar.ts}>
                <line x1={x} x2={x} y1={y(bar.high)} y2={y(bar.low)} stroke={color} />
                <rect
                  x={x - width * 0.3}
                  y={Math.min(y(bar.open), y(bar.close))}
                  width={width * 0.6}
                  height={Math.max(1, Math.abs(y(bar.open) - y(bar.close)))}
                  fill={color}
                />
              </g>
            );
          })}
          <text x="325" y="15" fill="#a8bedc" fontSize="9">
            {formatPrice(high)}
          </text>
          <text x="325" y="145" fill="#a8bedc" fontSize="9">
            {formatPrice(low)}
          </text>
          <text x="0" y="164" fill="#a8bedc" fontSize="10">
            {bars[0]?.ts.slice(0, 10)}
          </text>
          <text x="320" y="164" fill="#a8bedc" fontSize="10" textAnchor="end">
            {bars.at(-1)?.ts.slice(0, 10)}
          </text>
        </svg>
      )}
      <small className="rw-muted">
        Daily history through the signal session, {row.signalSession}. Not a live intraday chart.
      </small>
    </section>
  );
}

function Detail({ row, full, open }: { row: Recommendation; full: boolean; open: () => void }) {
  const plan = tradePlan(row);
  const inbox = useNotifications();
  const advisories = (inbox.data?.items ?? []).filter(
    (item) =>
      item.kind.startsWith("RECOMMENDATION_") &&
      item.kind !== "RECOMMENDATION_REVISED" &&
      item.link === `/v2/alerts?recommendation=${String(row.id)}`,
  );
  return (
    <aside
      className={`rw-card rw-detail ${full ? "rw-detail-full" : ""}`}
      aria-label="Selected recommendation"
    >
      <div className="rw-detail-heading">
        <span className="rw-symbol">{row.symbol.slice(0, 1)}</span>
        <div>
          <h2>
            {row.symbol} <small>NSE</small>
          </h2>
          <p>
            {row.strategy} · v{row.version}
          </p>
        </div>
        <Status state={row.state} />
      </div>
      <div className="rw-price">
        <Quote row={row} />
      </div>
      <PriceChart key={row.id} row={row} />
      <section className="rw-trade">
        <h3>
          <Target size={17} /> Trade plan
        </h3>
        <dl>
          <dt>{plan.nextOpen ? "Next-open reference" : "Entry trigger"}</dt>
          <dd>{money(plan.entry)}</dd>
          <dt>Maximum entry</dt>
          <dd>{money(plan.cap)}</dd>
          <dt>Target(s)</dt>
          <dd className="rw-positive">
            {plan.targets.length ? plan.targets.map(formatPrice).join(" / ") : "Not recorded"}
          </dd>
          <dt>Stop-loss</dt>
          <dd className="rw-negative">{money(plan.stop)}</dd>
          <dt>Invalidation</dt>
          <dd>{money(plan.invalidation)}</dd>
          <dt>Holding limit</dt>
          <dd>{plan.hold === undefined ? "Not recorded" : `${String(plan.hold)} sessions`}</dd>
          <dt>Valid until</dt>
          <dd>{istWhen(row.validUntil)}</dd>
          <dt>Plan / latest revision</dt>
          <dd>
            {row.planRevision} / {row.revision}
          </dd>
        </dl>
        {plan.stopReason && <p className="rw-muted">{plan.stopReason}</p>}
        {plan.invalidationReason && <p className="rw-muted">{plan.invalidationReason}</p>}
        <p className="rw-muted">Rule score: {plan.score ?? "Not recorded"} · Probability not calibrated</p>
      </section>
      <section className="rw-trade">
        <h3>Warnings</h3>
        {plan.warnings === null ? (
          <p>Warning evidence unavailable.</p>
        ) : plan.warnings.length === 0 ? (
          <p>No recorded warnings.</p>
        ) : (
          <ul className="rw-warnings">
            {plan.warnings.map((warning) => (
              <li key={warning}>{warning.replaceAll("_", " ")}</li>
            ))}
          </ul>
        )}
      </section>
      <section className="rw-trade" aria-label="Recommendation advisories">
        <h3>Recent advisories</h3>
        {inbox.isPending && <p>Loading advisories…</p>}
        {inbox.isError && <p role="alert">Advisory inbox unavailable.</p>}
        {inbox.isSuccess && advisories.length === 0 && (
          <p className="rw-muted">No matching advisories in the recent inbox.</p>
        )}
        {advisories.slice(0, 3).map((item) => (
          <div key={item.id} className="rw-advisory">
            <b className="rw-muted">
              {item.severity} · {istWhen(item.createdAt)}
            </b>
            <p>{item.message}</p>
          </div>
        ))}
        <a href={`/v2/alerts?recommendation=${String(row.id)}`}>View alerts and lifecycle history</a>
      </section>
      <div className="rw-detail-actions">
        {!full && (
          <button className="rw-primary" type="button" onClick={open}>
            View Full Analysis <ArrowRight size={16} />
          </button>
        )}
        <WatchlistToggle symbol={row.symbol} from="RADAR" />
      </div>
      {full && <Evidence row={row} />}
    </aside>
  );
}

function ContextPanels({ strategies }: { strategies: string[] }) {
  const market = useMarketOverview();
  const health = useStrategyHealth();
  const breadth = market.data?.breadth;
  return (
    <div className="rw-context">
      <section className="rw-card">
        <h3>
          <Activity size={17} /> Market pulse · EOD
        </h3>
        <dl>
          <dt>Regime</dt>
          <dd>{market.data?.regime.label ?? "Unavailable"}</dd>
          <dt>Advance / decline</dt>
          <dd>{breadth ? `${String(breadth.advances)} / ${String(breadth.declines)}` : "Unavailable"}</dd>
          <dt>Above 50 SMA</dt>
          <dd>{breadth ? `${breadth.aboveSma50Pct.toFixed(1)}%` : "Unavailable"}</dd>
        </dl>
        <small className="rw-muted">Session: {market.data?.session ?? "Unavailable"}</small>
      </section>
      <section className="rw-card">
        <h3>
          <ChartNoAxesCombined size={17} /> Strategy validation
        </h3>
        {strategies.length === 0 && <p>No strategies in this view.</p>}
        {strategies.slice(0, 5).map((strategy) => {
          const result = health.data?.strategies.find((item) => item.id === strategy)?.validation;
          return (
            <div className="rw-stat-line" key={strategy}>
              <span>{strategy}</span>
              <b>
                {result?.oosWinRatePct == null ? "Not measured" : `${result.oosWinRatePct.toFixed(1)}% OOS`}
              </b>
            </div>
          );
        })}
        <small className="rw-muted">Recorded out-of-sample validation, not setup probability.</small>
      </section>
      <section className="rw-card">
        <h3>
          <Layers size={17} /> Sector heatmap · EOD
        </h3>
        <div className="rw-heatmap">
          {market.data?.sectors.slice(0, 6).map((sector) => (
            <div
              key={sector.symbol}
              className={sector.changePct == null ? "" : sector.changePct >= 0 ? "positive" : "negative"}
            >
              <b>{sector.label}</b>
              <span>{sector.changePct == null ? "Unavailable" : `${sector.changePct.toFixed(2)}%`}</span>
            </div>
          ))}
        </div>
        {!market.data?.sectors.length && <p>Sector data unavailable.</p>}
      </section>
    </div>
  );
}

export function CanonicalRecommendationsPanel({ style }: { style: "SWING" | "INTRADAY" }) {
  const [view, setView] = useState<View>("radar");
  const [state, setState] = useState<(typeof states)[number]>("ALL");
  const [strategy, setStrategy] = useState("ALL");
  const [selectedId, setSelectedId] = useState<number | null>(null);
  const [search, setSearch] = useState("");
  const [auto, setAuto] = useState(true);
  const [sort, setSort] = useState("LATEST");
  const market = useMarketOverview();
  const [returnView, setReturnView] = useState<Exclude<View, "analysis">>("radar");
  const lifecycle = view === "lifecycle" || (view === "analysis" && returnView === "lifecycle");
  const historyView = lifecycle || view === "analysis";
  const query = useQuery({
    queryKey: ["canonical-recommendations", style, historyView ? "ALL" : "PUBLISHED"],
    queryFn: ({ signal }) =>
      getJson(
        `/api/v1/recommendations/current?style=${style}&state=${historyView ? "ALL" : "PUBLISHED"}`,
        rowsSchema,
        { signal },
      ),
    refetchInterval: auto ? (style === "INTRADAY" ? 5000 : 30000) : false,
    retry: false,
  });
  const rows = query.data ?? [];
  const strategies = [...new Set(rows.map((row) => row.strategy))].sort();
  const filtered = rows.filter(
    (row) =>
      (strategy === "ALL" || row.strategy === strategy) &&
      (!lifecycle || state === "ALL" || row.state === state) &&
      row.symbol.toLowerCase().includes(search.trim().toLowerCase()),
  );
  const ordered =
    sort === "RANK" || (strategy !== "ALL" && sort === "LATEST")
      ? [...filtered].sort(
          (a, b) =>
            b.signalSession.localeCompare(a.signalSession) ||
            (a.rank ?? 999) - (b.rank ?? 999) ||
            b.publishedAt.localeCompare(a.publishedAt),
        )
      : sort === "SYMBOL"
        ? [...filtered].sort((a, b) => a.symbol.localeCompare(b.symbol))
        : filtered;
  const visible = view === "radar" ? ordered.slice(0, 5) : ordered;
  const selected =
    view === "analysis"
      ? rows.find((row) => row.id === selectedId)
      : (visible.find((row) => row.id === selectedId) ?? visible[0]);
  useInstrumentInterest(
    view === "analysis" ? (selected ? [selected.instrumentId] : []) : visible.map((row) => row.instrumentId),
  );
  const label = style === "SWING" ? "Swing" : "Intraday";
  function switchView(next: Exclude<View, "analysis">) {
    setView(next);
    setStrategy("ALL");
    setSearch("");
    setState("ALL");
    setSelectedId(null);
  }
  return (
    <section className="rw" aria-label="Published strategy recommendations">
      <div className="rw-toolbar">
        <div className="rw-pills" role="group" aria-label="Opportunity workspace">
          <button
            type="button"
            aria-pressed={view === "radar"}
            onClick={() => {
              switchView("radar");
            }}
          >
            Top picks
          </button>
          <button
            type="button"
            aria-pressed={view === "all"}
            onClick={() => {
              switchView("all");
            }}
          >
            All recommendations
          </button>
          <button
            type="button"
            aria-pressed={view === "lifecycle"}
            onClick={() => {
              switchView("lifecycle");
            }}
          >
            Opportunity lifecycle
          </button>
        </div>
        <label className="rw-refresh">
          <input
            type="checkbox"
            checked={auto}
            onChange={(event) => {
              setAuto(event.target.checked);
            }}
          />{" "}
          Auto refresh ({style === "INTRADAY" ? "5s" : "30s"})
        </label>
        <button
          type="button"
          onClick={() => {
            void query.refetch();
          }}
        >
          Refresh
        </button>
      </div>
      <div className="rw-kpis">
        <div className="rw-kpi rw-mode">
          {style === "SWING" ? <CalendarDays /> : <Zap />}
          <div>
            <b>{label} opportunities</b>
            <small>Published strategy research</small>
          </div>
        </div>
        <div className="rw-kpi">
          <small>{lifecycle ? "Latest identities" : "Active setups returned"}</small>
          <b>
            {query.isSuccess ? rows.length : "—"}
            {rows.length === 100 ? "+" : ""}
          </b>
        </div>
        <div className="rw-kpi">
          <small>Strategies in view</small>
          <b>{query.isSuccess ? strategies.length : "—"}</b>
        </div>
        <div className="rw-kpi">
          <small>Probability</small>
          <b>Uncalibrated</b>
        </div>
        <div className="rw-kpi">
          <small>Market regime · EOD</small>
          <b>{market.data?.regime.label ?? "Unavailable"}</b>
          <small>{market.data?.session ?? "No session"}</small>
        </div>
      </div>
      {query.isPending && <p role="status">Loading published recommendations…</p>}
      {query.isError && (
        <p role="alert">Recommendation service unavailable. Last successfully loaded records may be shown.</p>
      )}
      {view === "analysis" ? (
        <>
          <button
            type="button"
            className="rw-back"
            onClick={() => {
              setView(returnView);
            }}
          >
            <ArrowLeft size={16} /> Back to {returnView === "lifecycle" ? "lifecycle" : "recommendations"}
          </button>
          {selected ? (
            <Detail
              row={selected}
              full
              open={() => {
                setView("analysis");
              }}
            />
          ) : (
            <p className="rw-empty">Selected recommendation unavailable in the current result set.</p>
          )}
        </>
      ) : (
        <>
          {lifecycle && (
            <div className="rw-kpis rw-lifecycle-kpis">
              {states.map((value) => (
                <button
                  key={value}
                  type="button"
                  aria-pressed={state === value}
                  onClick={() => {
                    setState(value);
                  }}
                >
                  <Status state={value} />
                  <b>
                    {query.isSuccess
                      ? rows.filter((row) => value === "ALL" || row.state === value).length
                      : "—"}
                  </b>
                </button>
              ))}
            </div>
          )}
          <div className="rw-toolbar rw-filters">
            <label>
              Strategy{" "}
              <select
                value={strategy}
                onChange={(event) => {
                  setStrategy(event.target.value);
                }}
              >
                <option value="ALL">All strategies</option>
                {strategies.map((value) => (
                  <option key={value} value={value}>
                    {value}
                  </option>
                ))}
              </select>
            </label>
            <label>
              Stock{" "}
              <input
                value={search}
                placeholder="Search symbol"
                onChange={(event) => {
                  setSearch(event.target.value);
                }}
              />
            </label>
            <label>
              Sort{" "}
              <select
                value={sort}
                onChange={(event) => {
                  setSort(event.target.value);
                }}
              >
                <option value="LATEST">Latest</option>
                <option value="RANK">Session / strategy rank</option>
                <option value="SYMBOL">Stock symbol</option>
              </select>
            </label>
            <span className="rw-muted">Rank is per strategy, not across strategies.</span>
          </div>
          <div className="rw-workspace">
            <div className="rw-left">
              <section className="rw-card rw-table-card">
                <header>
                  <h2>
                    {lifecycle
                      ? "Opportunity Lifecycle"
                      : view === "all"
                        ? `All ${label} Recommendations`
                        : `Top ${label} Opportunities`}
                  </h2>
                  <small>
                    {view === "radar" ? "Latest five active setups" : "Latest matching identities"} ·{" "}
                    {visible.length} shown
                  </small>
                </header>
                <div className="rw-table-scroll">
                  <table>
                    <thead>
                      <tr>
                        <th>Rank</th>
                        <th>Stock (NSE)</th>
                        <th>Strategy</th>
                        <th>Entry / cap</th>
                        <th>Target</th>
                        <th>Stop</th>
                        <th>State</th>
                        <th>Updated</th>
                      </tr>
                    </thead>
                    <tbody>
                      {visible.map((row) => {
                        const plan = tradePlan(row);
                        return (
                          <tr key={row.id} className={selected?.id === row.id ? "selected" : ""}>
                            <td>
                              <span className="rw-rank">{row.rank ?? "—"}</span>
                            </td>
                            <td>
                              <button
                                type="button"
                                className="rw-stock"
                                aria-pressed={selected?.id === row.id}
                                onClick={() => {
                                  setSelectedId(row.id);
                                }}
                              >
                                {row.symbol}
                              </button>
                              <Quote row={row} />
                            </td>
                            <td>
                              <span className="rw-strategy">{row.strategy}</span>
                              <small>
                                v{row.version} · rev {row.revision}
                              </small>
                            </td>
                            <td>
                              {money(plan.entry)}
                              <small>
                                {plan.nextOpen ? "Next open reference" : "Trigger"} · cap {money(plan.cap)}
                              </small>
                            </td>
                            <td className="rw-positive">
                              {plan.targets.length ? plan.targets.map(formatPrice).join(" / ") : "—"}
                            </td>
                            <td className="rw-negative">{money(plan.stop)}</td>
                            <td>
                              <Status state={row.state} />
                            </td>
                            <td>
                              <small>{istWhen(row.publishedAt)}</small>
                            </td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>
                {query.isSuccess && visible.length === 0 && (
                  <p className="rw-empty">
                    No recommendations match these filters. The system will show published opportunities when
                    eligible evaluations are available.
                  </p>
                )}
                {view === "radar" && (
                  <button
                    type="button"
                    className="rw-primary rw-all"
                    onClick={() => {
                      setView("all");
                    }}
                  >
                    View All Recommendations <ArrowRight size={16} />
                  </button>
                )}
              </section>
              {!lifecycle && <ContextPanels strategies={strategies} />}
            </div>
            {selected && (
              <Detail
                key={selected.id}
                row={selected}
                full={false}
                open={() => {
                  setSelectedId(selected.id);
                  setReturnView(view === "lifecycle" ? "lifecycle" : view === "all" ? "all" : "radar");
                  setView("analysis");
                }}
              />
            )}
          </div>
        </>
      )}
      <p className="rw-foot">
        Research only · Not an order or an approved trade. No inferred win probability or expected return.
        Showing at most 100 recent records per API request; counts are scoped to the returned records.
      </p>
    </section>
  );
}
