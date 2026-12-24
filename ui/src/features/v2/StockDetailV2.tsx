import { ApiError } from "@/api/client";
import { StoredStock } from "./StockMatrixV2";
import { useInstrumentInterest } from "@/features/realtime/realtime-context";
import { RealtimePriceLabel } from "@/features/realtime/RealtimePriceLabel";
import { useMemo, useRef, useState, type ReactNode } from "react";
import { toast } from "sonner";
import { getRouteApi, Link } from "@tanstack/react-router";
import {
  Activity,
  ArrowRight,
  BarChart3,
  Bot,
  Building2,
  Check,
  ChevronLeft,
  ChevronRight,
  CircleHelp,
  Compass,
  Flame,
  GitCompare,
  Info,
  LineChart,
  Mountain,
  Send,
  ShieldAlert,
  Sparkles,
  Target,
  TrendingDown,
  TrendingUp,
  X,
  Zap,
} from "lucide-react";
import {
  useAsk,
  useCandles,
  useDiscovery,
  useIntradayOpportunities,
  useLoadCandles,
  useStockOverview,
} from "@/api/queries";
import type { DiscoveryView, StockOverview } from "@/api/schemas";
import { rangeDates, RANGES, toChartBars, type RangeKey } from "@/lib/candles";
import { istHm } from "@/lib/time";
import { num, patternLabel, pct } from "./patterns";
import { PriceAreaChart } from "./PriceAreaChart";
import {
  bestPlan,
  discoveryRank,
  factorRows,
  planLevels,
  riskFactors,
  sessionChange,
  similar,
  strategyName,
  todaysChanges,
  type FactorRow,
} from "./stock-detail";
import { useCompany, useRanks } from "./stock-research";
import { FundamentalsTab, IntelligenceTab, NewsList, NewsTab, OptionsTab, PeersTab } from "./StockTabs";
import { PaperBuyButton } from "./PaperBuyButton";
import { WatchlistToggle } from "./WatchlistToggle";
import "./stock-detail-v2.css";

const route = getRouteApi("/v2-layout/v2/stocks/$symbol");

/** Same limit as the Opportunity Radar, so both screens share one cached discovery run. */
const DISCOVERY_LIMIT = 100;

const TABS = [
  "Overview",
  "Intelligence",
  "Strategy Signals",
  "Fundamentals",
  "News & Events",
  "Peer Comparison",
  "Options View",
] as const;
type Tab = (typeof TABS)[number];
const tabId = (t: Tab) => `stock-tab-${t.toLowerCase().replace(/[^a-z]+/g, "-")}`;

/** Icon and colour per discovery factor id (selection.DiscoveryScorer). */
const FACTOR_STYLE: Record<string, { icon: typeof Activity; color: string }> = {
  "momentum-20d": { icon: Zap, color: "#7b5cff" },
  "momentum-60d": { icon: TrendingUp, color: "#5d6bff" },
  "trend-alignment": { icon: LineChart, color: "#19c37d" },
  "volume-expansion": { icon: BarChart3, color: "#ff9c18" },
  "52w-high-proximity": { icon: Mountain, color: "#9b6bff" },
  "relative-strength-60d": { icon: Target, color: "#3e8bff" },
  "market-context": { icon: Compass, color: "#2bb3c7" },
};
const FALLBACK_COLORS = ["#7b5cff", "#3e8bff", "#19c37d", "#ff9c18", "#9b6bff", "#2bb3c7", "#e94b68"];
const factorStyle = (id: string, i: number) =>
  FACTOR_STYLE[id] ?? { icon: Activity, color: FALLBACK_COLORS[i % FALLBACK_COLORS.length] ?? "#3e8bff" };

/** Score badge colour, as in the design: strong green, mid amber, weak orange. */
const scoreTone = (s: number) => (s >= 75 ? "good" : s >= 60 ? "mid" : "weak");

const inr = (v: number) =>
  `₹${v.toLocaleString("en-IN", { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;

export function StockDetailV2() {
  const { symbol } = route.useParams();
  // A new share starts on its first tab, with nothing of the share before.
  return <StockPage key={symbol} symbol={symbol} />;
}

function StockPage({ symbol }: { symbol: string }) {
  const { range } = route.useSearch();
  const overview = useStockOverview(symbol);
  const o = overview.data;
  useInstrumentInterest(o ? [o.instrumentId] : []);
  const [tab, setTab] = useState<Tab>("Overview");
  const tabRefs = useRef<Array<HTMLButtonElement | null>>([]);

  const panel = () => {
    switch (tab) {
      case "Intelligence":
        return <IntelligenceTab symbol={symbol} o={o} />;
      case "Fundamentals":
        return <FundamentalsTab symbol={symbol} />;
      case "News & Events":
        return <NewsTab symbol={symbol} />;
      case "Peer Comparison":
        return <PeersTab symbol={symbol} />;
      case "Options View":
        return <OptionsTab symbol={symbol} />;
      default:
        // These two are computed from stored prices; the others also work without them.
        if (o) {
          return tab === "Overview" ? (
            <Overview o={o} initialRange={range ?? "6M"} />
          ) : (
            <StrategySignals o={o} />
          );
        }
        return overview.error ? (
          <div className="sd-card sd-error" role="alert">
            <b>Could not load {symbol}</b>
            <p>{overview.error.message}</p>
          </div>
        ) : (
          <p className="sd-note">Loading {symbol}…</p>
        );
    }
  };

  return (
    <div className="sd-root">
      <Link to="/v2/opportunities" className="sd-back">
        <ChevronLeft size={13} /> Back to Opportunity Radar
      </Link>
      {overview.error instanceof ApiError && overview.error.code === "FEATURE_DISABLED" && !o ? (
        <StoredStock symbol={symbol} />
      ) : (
        <>
          {o ? (
            <Header o={o} />
          ) : (
            <header className="sd-header">
              <div className="sd-title">
                <h1>{symbol}</h1>
              </div>
            </header>
          )}
          <nav
            className="sd-tabs"
            role="tablist"
            aria-label="Stock detail sections"
            onKeyDown={(e) => {
              const last = TABS.length - 1;
              const at = TABS.indexOf(tab);
              const to = {
                Home: 0,
                End: last,
                ArrowRight: at === last ? 0 : at + 1,
                ArrowLeft: at === 0 ? last : at - 1,
              }[e.key];
              const next = to === undefined ? undefined : TABS[to];
              if (to === undefined || !next) return;
              e.preventDefault();
              setTab(next);
              tabRefs.current[to]?.focus();
            }}
          >
            {TABS.map((t, index) => (
              <button
                key={t}
                ref={(el) => {
                  tabRefs.current[index] = el;
                }}
                type="button"
                role="tab"
                id={tabId(t)}
                aria-controls="stock-detail-panel"
                className={t === tab ? "active" : ""}
                aria-selected={t === tab}
                tabIndex={t === tab ? 0 : -1}
                onClick={() => {
                  setTab(t);
                }}
              >
                {t}
              </button>
            ))}
          </nav>
          <div id="stock-detail-panel" role="tabpanel" aria-labelledby={tabId(tab)} tabIndex={0}>
            {panel()}
          </div>
        </>
      )}
    </div>
  );
}

function Header({ o }: { o: StockOverview }) {
  const change = sessionChange(o);
  const tone = change == null ? "" : change.abs >= 0 ? "up" : "down";
  return (
    <header className="sd-header">
      <div className="sd-logo" aria-hidden="true">
        {o.symbol.slice(0, 1)}
      </div>
      <div className="sd-title">
        <h1>{o.symbol}</h1>
        <p>{o.name}</p>
      </div>
      <div className="sd-chips">
        <span>NSE</span>
        {o.discovery?.patterns.slice(0, 3).map((p) => (
          <span key={p}>{patternLabel(p)}</span>
        ))}
      </div>
      {o.indices.length > 0 && (
        <span className="sd-index">
          <Building2 size={14} /> In {o.indices.map((i) => i.replace(/^NIFTY/, "NIFTY ")).join(", ")}
        </span>
      )}
      <div
        className="sd-price"
        title={`Close of ${o.lastBar.date} from stored daily candles, not a live quote`}
      >
        <b>{inr(o.lastBar.close)}</b>
        {change && (
          <strong className={tone}>
            {change.abs >= 0 ? "+" : ""}
            {change.abs.toFixed(2)} ({pct(change.pct)})
          </strong>
        )}
        <small className="sd-price-meta">
          {o.source} · End-of-day close · {o.lastBar.date}
        </small>
        <RealtimePriceLabel instrumentId={o.instrumentId} />
      </div>
      <div className="sd-actions">
        <WatchlistToggle symbol={o.symbol} from="STOCK_PAGE" /> <PaperBuyButton symbol={o.symbol} />
      </div>
    </header>
  );
}

function Overview({ o, initialRange }: { o: StockOverview; initialRange: ChartRange }) {
  const discovery = useDiscovery(DISCOVERY_LIMIT);
  const found = discoveryRank(discovery.data, o.symbol);
  const factors = useMemo(() => factorRows(o), [o]);
  // Discovery on request and the language model exist only with the developer tools.
  const tools = !(discovery.error instanceof ApiError && discovery.error.code === "FEATURE_DISABLED");
  const ranks = useRanks(o.symbol);
  const stored = ranks.data?.find((r) => r.session === o.asOf)?.rank ?? null;
  const rank = found ?? stored;

  return (
    <div className={tools ? "sd-grid" : "sd-grid sd-live-grid"}>
      <ScoreCard
        o={o}
        rank={rank}
        found={found != null}
        discovery={discovery.data}
        pending={discovery.isPending || ranks.isPending}
      />
      <RegimeCard o={o} />
      <SectorCard symbol={o.symbol} />
      <WhyCard o={o} rank={rank} factors={factors} />
      <ChangedCard o={o} rank={rank} />
      {tools && <SummaryCard o={o} rank={rank} />}
      {tools && <AuraCard o={o} rank={rank} peer={similar(discovery.data, o, 1)[0]?.symbol} />}
      <PriceCard o={o} initialRange={initialRange} />
      <MetricsCard o={o} />
      <RiskCard o={o} />
      <AgreementCard o={o} />
      <ChecklistCard o={o} />
      <SignalsCard o={o} />
      {tools && <SimilarCard o={o} discovery={discovery.data} />}
      <NewsCard symbol={o.symbol} />
    </div>
  );
}

function ScoreCard({
  o,
  rank,
  found,
  discovery,
  pending,
}: {
  o: StockOverview;
  rank: number | null;
  found: boolean;
  discovery: DiscoveryView | undefined;
  pending: boolean;
}) {
  const ring = o.combinedScore ?? 0;
  return (
    <section className="sd-card sd-a-score" aria-label="Rank and scores">
      <div className="sd-stat">
        <span className="sd-label">Rank</span>
        <b className="sd-huge">{rank == null ? "—" : `#${rank}`}</b>
        <small>
          {rank != null
            ? found
              ? `(of ${discovery?.discovered ?? "—"} discovered)`
              : `By discovery score, ${o.asOf}`
            : pending
              ? "Loading discovery…"
              : discovery
                ? `Not in the top ${DISCOVERY_LIMIT}`
                : "Not scored that day"}
        </small>
      </div>
      <div className="sd-stat">
        <span className="sd-label">
          Combined Score <Info size={11} />
        </span>
        <b className="sd-huge">
          {o.combinedScore == null ? "—" : num(o.combinedScore, 0)}
          <em>/100</em>
        </b>
        <small>{o.combinedScore == null ? "No approved strategy passed" : "Approved strategies"}</small>
      </div>
      <Ring value={ring} size={70} stroke={9} className="sd-score-ring">
        <Sparkles size={16} />
      </Ring>
      <div className="sd-stat">
        <span className="sd-label">Discovery Score</span>
        <b className="sd-huge">{o.discovery ? num(o.discovery.score, 0) : "—"}</b>
        <small>
          {o.discovery ? "/100 · Price and volume" : `Not scored (${o.discoverySkip ?? "unknown"})`}
        </small>
      </div>
    </section>
  );
}

function RegimeCard({ o }: { o: StockOverview }) {
  const r = o.regime;
  const aligned = r?.regime === "BULLISH" && o.evaluations.some((e) => e.status === "PASSED");
  const label = r?.regime === "BULLISH" ? "Bullish" : r?.regime === "BEARISH" ? "Bearish" : "Sideways";
  return (
    <section className="sd-card sd-a-regime" aria-label="Market regime alignment">
      <span className="sd-label">Market Regime Alignment</span>
      {r ? (
        <>
          <span className={`sd-regime ${r.regime.toLowerCase()}`}>
            <TrendingUp size={13} /> {label}
          </span>
          <small title={r.evidence}>
            {aligned ? "Aligned with" : "Market in a"} {label.toLowerCase()} regime (NIFTY 50)
          </small>
        </>
      ) : (
        <small>Regime unavailable for {o.asOf}</small>
      )}
    </section>
  );
}

function SectorCard({ symbol }: { symbol: string }) {
  const company = useCompany(symbol);
  return (
    <section className="sd-card sd-a-sector" aria-label="Sector">
      <span className="sd-label">Sector</span>
      <div className="sd-sector">
        <i>
          <Flame size={20} />
        </i>
        <span>
          <b>{company.data?.sector ?? "—"}</b>
          <small>
            {company.isPending ? "Loading…" : company.data?.sector ? "From Upstox" : "Sector not available"}
          </small>
        </span>
      </div>
    </section>
  );
}

function WhyCard({ o, rank, factors }: { o: StockOverview; rank: number | null; factors: FactorRow[] }) {
  const title = rank == null ? `Why does ${o.symbol} score this way?` : `Why is ${o.symbol} Ranked #${rank}?`;
  return (
    <Card className="sd-a-why" title={title} info>
      {factors.length === 0 ? (
        <p className="sd-note">Discovery did not score this share ({o.discoverySkip}).</p>
      ) : (
        <div className="sd-why">
          <table className="sd-table">
            <thead>
              <tr>
                <th>Factor</th>
                <th>Score</th>
                <th>Weight</th>
                <th>Contribution</th>
              </tr>
            </thead>
            <tbody>
              {factors.map((f, i) => {
                const { icon: Icon, color } = factorStyle(f.id, i);
                return (
                  <tr key={f.id} title={f.evidence}>
                    <td>
                      <span className="sd-ficon" style={{ background: color }}>
                        <Icon size={12} />
                      </span>
                      {f.name}
                    </td>
                    <td>
                      <span className={`sd-score ${scoreTone(f.score)}`}>{num(f.score, 0)}</span>
                    </td>
                    <td>{num(f.weightPct, 0)}%</td>
                    <td>
                      <span className="sd-bar">
                        <i style={{ width: `${Math.min(100, f.score)}%`, background: color }} />
                      </span>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
          <div className="sd-donut-wrap">
            <Donut
              parts={factors.map((f, i) => ({ value: f.contribution, color: factorStyle(f.id, i).color }))}
            >
              <b>{num(o.discovery?.score, 0)}</b>
              <small>Overall</small>
              <small>Score</small>
            </Donut>
            <ul className="sd-legend">
              {factors.map((f, i) => (
                <li key={f.id}>
                  <i style={{ background: factorStyle(f.id, i).color }} />
                  <span>{f.name}</span>
                  <b>{num(f.contribution, 0)}</b>
                </li>
              ))}
            </ul>
          </div>
        </div>
      )}
    </Card>
  );
}

function ChangedCard({ o, rank }: { o: StockOverview; rank: number | null }) {
  const changes = todaysChanges(o);
  return (
    <Card className="sd-a-changed" title="What Changed Today?">
      <div className="sd-ranks">
        <div className="today">
          <small>Current discovery rank</small>
          <b>{rank == null ? "—" : `#${rank}`}</b>
        </div>
        <small className="sd-rank-note">
          {rank == null
            ? "Rank unavailable for this discovery run."
            : "Earlier days are on the Intelligence tab."}
        </small>
      </div>
      <ul className="sd-changes">
        {changes.map((c) => (
          <li key={c.text}>
            <i className={c.tone}>
              {c.tone === "down" ? <TrendingDown size={12} /> : <TrendingUp size={12} />}
            </i>
            {c.text}
          </li>
        ))}
      </ul>
    </Card>
  );
}

/** Facts the model may use. Code computes them; the model only explains (CLAUDE.md). */
function facts(o: StockOverview, rank: number | null): string {
  const lines = [
    `Share: ${o.symbol} (${o.name}), NSE, session ${o.asOf}, close ${o.lastBar.close}.`,
    `Discovery rank: ${rank ?? "not in the discovered list"}. Discovery score: ${o.discovery?.score ?? "none"}.`,
    `Combined strategy score: ${o.combinedScore ?? "none (no approved strategy passed)"}.`,
    `Market regime: ${o.regime ? `${o.regime.regime} (${o.regime.evidence})` : "unknown"}.`,
    ...o.evaluations.map(
      (e) => `Strategy ${strategyName(e.strategy)}: ${e.status}, score ${e.score}. ${e.explanation}`,
    ),
    ...(o.discovery?.factors ?? []).map((f) => `Evidence: ${f.evidence}`),
  ];
  return lines.join("\n");
}

const prompt = (o: StockOverview, rank: number | null, q: string) =>
  "You explain stock research for a paper-trading tool. Use only the facts below; say so when they " +
  "do not answer the question. Do not give investment advice and do not invent numbers.\n\nFacts:\n" +
  facts(o, rank) +
  `\n\nQuestion: ${q}`;

function SummaryCard({ o, rank }: { o: StockOverview; rank: number | null }) {
  const llm = useAsk();
  const [text, setText] = useState<{ body: string; model: string } | null>(null);
  const run = async () => {
    try {
      const r = await llm.mutateAsync(
        prompt(o, rank, "Write a four-sentence research summary of this share for today, in plain prose."),
      );
      setText({ body: r.text, model: r.model });
    } catch {
      // llm.error is rendered below.
    }
  };
  return (
    <Card
      className="sd-a-summary"
      title="AI Research Summary"
      aside={
        <span className="sd-ai">
          <Sparkles size={11} /> AI
        </span>
      }
    >
      <div className="sd-summary">
        {text ? (
          <>
            {/* Untrusted model output: plain text only, never HTML, and it triggers nothing. */}
            <p>{text.body}</p>
            <small>{text.model} · unverified model output</small>
          </>
        ) : (
          <p className="sd-note">
            {llm.isPending
              ? "Writing a summary from today's computed facts…"
              : "Aura explains today's computed scores, strategy results and regime in plain words. The model only interprets; every number comes from Java."}
          </p>
        )}
        {llm.error && <p className="sd-note down">{llm.error.message}</p>}
      </div>
      <button type="button" className="sd-cta" disabled={llm.isPending} onClick={() => void run()}>
        {text ? "Regenerate Analysis" : "View Detailed Analysis"} <ArrowRight size={13} />
      </button>
    </Card>
  );
}

function AuraCard({ o, rank, peer }: { o: StockOverview; rank: number | null; peer: string | undefined }) {
  const llm = useAsk();
  const [draft, setDraft] = useState("");
  const [answer, setAnswer] = useState<{ q: string; text: string; model: string } | null>(null);
  const questions = [
    {
      icon: CircleHelp,
      q:
        rank == null
          ? `Why does ${o.symbol} score this way today?`
          : `Why is ${o.symbol} ranked #${rank} today?`,
    },
    { icon: ShieldAlert, q: "What would invalidate this setup?" },
    ...(peer ? [{ icon: GitCompare, q: `Compare ${o.symbol} with ${peer}` }] : []),
    { icon: Target, q: "Which strategy conditions are weakest?" },
    { icon: Activity, q: "Summarize the evidence behind today's score" },
  ];
  const submit = async (q: string) => {
    if (!q.trim() || llm.isPending) return;
    setDraft("");
    try {
      const r = await llm.mutateAsync(prompt(o, rank, q));
      setAnswer({ q, text: r.text, model: r.model });
    } catch {
      // llm.error is rendered below.
    }
  };
  return (
    <section className="sd-card sd-a-aura" aria-label="Aura AI">
      <header className="sd-aura-head">
        <i>
          <Bot size={16} />
        </i>
        <span>
          <b>
            Aura AI <em>BETA</em>
          </b>
          <small>Your research copilot</small>
        </span>
      </header>
      <div className="sd-aura-body">
        {answer ? (
          <div className="sd-answer">
            <b>{answer.q}</b>
            {/* Untrusted model output: plain text only, never HTML, and it triggers nothing. */}
            <p>{answer.text}</p>
            <small>{answer.model} · unverified model output</small>
            <button
              type="button"
              onClick={() => {
                setAnswer(null);
              }}
            >
              Back to suggestions
            </button>
          </div>
        ) : (
          questions.map(({ icon: Icon, q }) => (
            <button
              key={q}
              type="button"
              className="sd-suggest"
              disabled={llm.isPending}
              onClick={() => {
                void submit(q);
              }}
            >
              <i>
                <Icon size={15} />
              </i>
              <span>{q}</span>
            </button>
          ))
        )}
        {llm.isPending && <p className="sd-note">Thinking…</p>}
        {llm.error && <p className="sd-note down">{llm.error.message}</p>}
      </div>
      <form
        className="sd-ask"
        onSubmit={(e) => {
          e.preventDefault();
          void submit(draft);
        }}
      >
        <input
          aria-label="Ask Aura about this share"
          placeholder="Ask anything..."
          value={draft}
          onChange={(e) => {
            setDraft(e.target.value);
          }}
        />
        <button type="submit" aria-label="Ask" disabled={llm.isPending || !draft.trim()}>
          <Send size={14} />
        </button>
      </form>
    </section>
  );
}

const CHART_RANGES = [...(Object.keys(RANGES) as RangeKey[]), "ALL"] as const;
type ChartRange = (typeof CHART_RANGES)[number];

function PriceCard({ o, initialRange }: { o: StockOverview; initialRange: ChartRange }) {
  const [range, setRange] = useState<ChartRange>(initialRange);
  const [now] = useState(() => new Date());
  const { from, to } =
    range === "ALL" ? { from: "2000-01-01", to: rangeDates("1M", now).to } : rangeDates(range, now);
  const q = useCandles(o.symbol, from, to);
  const loadCandles = useLoadCandles();
  const bars = useMemo(() => toChartBars(q.data ?? []), [q.data]);
  const first = bars[0];
  const last = bars.at(-1);
  const change = first && last && first.close > 0 ? (last.close - first.close) / first.close : null;
  return (
    <Card className="sd-a-price" title="Price & Volume Context" info>
      <div className="sd-price-top">
        <div className="sd-ranges" role="group" aria-label="Chart range">
          {CHART_RANGES.map((r) => (
            <button
              key={r}
              type="button"
              className={r === range ? "active" : ""}
              aria-pressed={r === range}
              onClick={() => {
                setRange(r);
              }}
            >
              {r}
            </button>
          ))}
        </div>
        {last && (
          <div className="sd-price-box">
            <b>{inr(last.close)}</b>
            {change != null && (
              <small className={change >= 0 ? "up" : "down"}>
                {pct(change)} ({range})
              </small>
            )}
          </div>
        )}
      </div>
      <div className="sd-chart">
        {q.isPending ? (
          <p className="sd-note">Loading candles…</p>
        ) : q.isError ? (
          <p className="sd-note" role="alert">
            Candles could not be loaded: {q.error.message}{" "}
            <button type="button" className="sd-load-candles" onClick={() => void q.refetch()}>
              Retry
            </button>
          </p>
        ) : bars.length === 0 ? (
          <div className="sd-note">
            <p>No stored end-of-day candles in this range.</p>
            <p>Request the configured provider history; missing sessions will remain missing.</p>
            {import.meta.env.DEV ? (
              <button
                type="button"
                className="sd-load-candles"
                disabled={loadCandles.isPending}
                onClick={() => {
                  void toast.promise(loadCandles.mutateAsync({ symbol: o.symbol, from, to }), {
                    loading: `Requesting ${o.symbol} candles from the provider…`,
                    success: (result) =>
                      `${result.symbol}: stored ${result.stored} of ${result.fetched} bars from ${result.source}` +
                      (result.issues.length ? ` (${result.issues.length} issues)` : ""),
                    error: (error) =>
                      `Could not load candles: ${error instanceof Error ? error.message : "request failed"}`,
                  });
                }}
              >
                {loadCandles.isPending ? "Loading provider data…" : "Load EOD candles"}
              </button>
            ) : (
              <p>Provider history loading is unavailable in this environment.</p>
            )}
          </div>
        ) : (
          <PriceAreaChart bars={bars} />
        )}
      </div>
    </Card>
  );
}

function MetricsCard({ o }: { o: StockOverview }) {
  const d = o.discovery;
  const rows: [string, string][] = [
    ["Return 20D", pct(d?.return20d)],
    ["Return 60D", pct(d?.return60d)],
    ["RS vs NIFTY (60D)", pct(d?.relativeStrength60d)],
    ["Volume vs 20D Avg", d?.volumeRatio20d == null ? "—" : `${num(d.volumeRatio20d)}x`],
    ["RSI (14)", num(d?.rsi14, 1)],
    ["From 52W High", pct(d?.distanceFrom52wHigh)],
  ];
  return (
    <Card className="sd-a-metrics" title="Key Metrics" info>
      <dl className="sd-metrics">
        {rows.map(([k, v]) => (
          <div key={k}>
            <dt>{k}</dt>
            <dd>{v}</dd>
          </div>
        ))}
      </dl>
    </Card>
  );
}

function RiskCard({ o }: { o: StockOverview }) {
  const best = bestPlan(o);
  const levels = best?.plan ? planLevels(best.plan) : null;
  const risks = riskFactors(o);
  const rr = levels?.rewardRisk ?? null;
  return (
    <Card className="sd-a-risk" title="Opportunity Risk Analysis" info>
      <div className="sd-updown">
        <div>
          <small>Upside to Target</small>
          <b className="up">{levels?.upside == null ? "—" : pct(levels.upside, false)}</b>
        </div>
        <div>
          <small>Downside to Stop</small>
          <b className="down">{levels?.downside == null ? "—" : pct(levels.downside, false)}</b>
        </div>
      </div>
      <div className="sd-rr">
        <small>Risk / Reward Ratio</small>
        <div>
          <span className="sd-rr-bar">
            <i style={{ width: rr == null ? "0%" : `${Math.min(100, (rr / (rr + 1)) * 100)}%` }} />
          </span>
          <b>{rr == null ? "—" : `1 : ${num(rr, 1)}`}</b>
        </div>
      </div>
      {rr == null && (
        <p className="sd-risk-note">
          No approved strategy provides complete target and stop levels. This research view is not a trade
          setup.
        </p>
      )}
      <small className="sd-label">Risk Factors</small>
      <ul className="sd-risks">
        {risks.length === 0 ? (
          <li>{best ? "No failed required conditions" : "No strategy evaluated"}</li>
        ) : (
          risks.map((r) => (
            <li key={r} title={r}>
              {r}
            </li>
          ))
        )}
      </ul>
    </Card>
  );
}

function AgreementCard({ o }: { o: StockOverview }) {
  const passed = o.evaluations.filter((e) => e.status === "PASSED");
  const total = o.evaluations.length;
  return (
    <Card className="sd-a-agree" title="Strategy Agreement" info>
      <div className="sd-agree">
        <Ring
          value={total ? (passed.length / total) * 100 : 0}
          size={104}
          stroke={11}
          className="sd-agree-ring"
        >
          <b>
            {passed.length} <em>/ {total}</em>
          </b>
          <small>Strategies</small>
          <small>Aligned</small>
        </Ring>
        <ul>
          {(passed.length > 0 ? passed : o.evaluations.slice(0, 3)).map((e) => (
            <li key={e.strategy} className={e.status === "PASSED" ? "up" : "sd-muted"}>
              {strategyName(e.strategy)}
            </li>
          ))}
        </ul>
      </div>
    </Card>
  );
}

function ChecklistCard({ o }: { o: StockOverview }) {
  return (
    <section className="sd-card sd-a-check" aria-label="Strategy checklist">
      <ul className="sd-checklist">
        {o.evaluations.map((e) => (
          <li key={e.strategy} title={e.explanation}>
            <i className={e.status === "PASSED" ? "yes" : "no"}>
              {e.status === "PASSED" ? <Check size={12} /> : <X size={12} />}
            </i>
            {strategyName(e.strategy)}
          </li>
        ))}
        {o.evaluations.length === 0 && (
          <li className="sd-muted">Strategies not evaluated ({o.selectionSkip})</li>
        )}
      </ul>
    </section>
  );
}

const titleCase = (s: string) =>
  s
    .toLowerCase()
    .split("_")
    .map((w) => w.charAt(0).toUpperCase() + w.slice(1))
    .join(" ");

function SignalsCard({ o }: { o: StockOverview }) {
  const q = useIntradayOpportunities();
  const signals = (q.data ?? []).filter((s) => s.symbol === o.symbol).slice(0, 4);
  return (
    <Card
      className="sd-a-signals"
      title="Recent Signals & Timeline"
      aside={
        <span className="sd-live">
          <Zap size={11} /> Live
        </span>
      }
    >
      {signals.length === 0 ? (
        <p className="sd-note">
          {q.error
            ? "Intraday signals unavailable."
            : "No intraday signals for this share today. They need the live feed."}
        </p>
      ) : (
        <ul className="sd-timeline">
          {signals.map((s) => (
            <li key={s.id}>
              <i className={s.state === "INVALIDATED" ? "down" : "up"} />
              <time>{istHm(new Date(s.candleTime))}</time>
              <span>
                <b>
                  {titleCase(s.signalType)} · {s.state.toLowerCase()}
                </b>
                <small>{s.rationale}</small>
              </span>
              <ChevronRight size={14} />
            </li>
          ))}
        </ul>
      )}
    </Card>
  );
}

function SimilarCard({ o, discovery }: { o: StockOverview; discovery: DiscoveryView | undefined }) {
  const list = similar(discovery, o);
  return (
    <Card
      className="sd-a-similar"
      title="Similar Opportunities"
      aside={
        <span className="sd-ai">
          <Sparkles size={11} /> From discovery
        </span>
      }
    >
      {list.length === 0 ? (
        <p className="sd-note">No other discovered shares today.</p>
      ) : (
        <div className="sd-similar">
          {list.map((c) => (
            <Link key={c.symbol} to="/v2/stocks/$symbol" params={{ symbol: c.symbol }}>
              <header>
                <span className="sd-mini-logo">{c.symbol.slice(0, 1)}</span>
                <span>
                  <b>{c.symbol}</b>
                  <small>{c.name}</small>
                </span>
              </header>
              <div className="sd-sim-mid">
                <span>
                  <small>Score</small>
                  <b>{num(c.discoveryScore, 0)}</b>
                </span>
                <Sparkline symbol={c.symbol} />
              </div>
              <small className={(c.return20d ?? 0) >= 0 ? "up" : "down"}>{pct(c.return20d)} (20D)</small>
              <div className="sd-sim-tags">
                {c.strategyPatterns.slice(0, 2).map((p) => (
                  <span key={p}>{patternLabel(p)}</span>
                ))}
              </div>
            </Link>
          ))}
        </div>
      )}
    </Card>
  );
}

function Sparkline({ symbol }: { symbol: string }) {
  const [now] = useState(() => new Date());
  const { from, to } = rangeDates("3M", now);
  const q = useCandles(symbol, from, to);
  const closes = (q.data ?? []).map((c) => c.close);
  if (closes.length < 2) return <svg className="sd-spark" viewBox="0 0 100 32" aria-hidden="true" />;
  const lo = Math.min(...closes);
  const hi = Math.max(...closes);
  const span = hi - lo || 1;
  const points = closes
    .map((c, i) => `${(i / (closes.length - 1)) * 100},${30 - ((c - lo) / span) * 28}`)
    .join(" ");
  const up = (closes.at(-1) ?? 0) >= (closes[0] ?? 0);
  return (
    <svg className="sd-spark" viewBox="0 0 100 32" preserveAspectRatio="none" aria-hidden="true">
      <polyline points={points} fill="none" stroke={up ? "#19d27c" : "#ff5b6e"} strokeWidth="1.6" />
    </svg>
  );
}

function NewsCard({ symbol }: { symbol: string }) {
  return (
    <Card className="sd-a-news" title="Latest News & Events">
      <NewsList symbol={symbol} limit={4} />
    </Card>
  );
}

function StrategySignals({ o }: { o: StockOverview }) {
  if (o.evaluations.length === 0) {
    return <p className="sd-card sd-note">Strategies were not evaluated ({o.selectionSkip}).</p>;
  }
  return (
    <div className="sd-signals">
      {o.evaluations.map((e) => (
        <Card
          key={e.strategy}
          title={strategyName(e.strategy)}
          aside={<span className={`sd-pill ${e.status.toLowerCase()}`}>{e.status.replace("_", " ")}</span>}
        >
          <p className="sd-note">{e.explanation}</p>
          <table className="sd-table">
            <thead>
              <tr>
                <th>Condition</th>
                <th>Value</th>
                <th>Threshold</th>
                <th>Outcome</th>
              </tr>
            </thead>
            <tbody>
              {e.conditions.map((c) => (
                <tr key={c.id}>
                  <td>
                    {c.description}
                    {!c.required && <small className="sd-muted"> · optional</small>}
                  </td>
                  <td>{num(c.value)}</td>
                  <td>{c.threshold}</td>
                  <td className={c.outcome === "PASS" ? "up" : c.outcome === "FAIL" ? "down" : "sd-muted"}>
                    {c.outcome}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </Card>
      ))}
    </div>
  );
}

function Ring({
  value,
  size,
  stroke,
  className,
  children,
}: {
  value: number;
  size: number;
  stroke: number;
  className?: string;
  children?: ReactNode;
}) {
  const r = size / 2 - stroke / 2 - 1;
  const c = 2 * Math.PI * r;
  const v = Math.max(0, Math.min(100, value));
  const gradient = `sd-ring-grad-${size}`;
  return (
    <div className={`sd-ring ${className ?? ""}`} style={{ width: size, height: size }}>
      <svg width={size} height={size} viewBox={`0 0 ${size} ${size}`} aria-hidden="true">
        <defs>
          <linearGradient id={gradient} x1="0" y1="0" x2="1" y2="1">
            <stop offset="0%" stopColor="#19d27c" />
            <stop offset="100%" stopColor="#159cff" />
          </linearGradient>
        </defs>
        <circle cx={size / 2} cy={size / 2} r={r} className="track" strokeWidth={stroke} />
        <circle
          cx={size / 2}
          cy={size / 2}
          r={r}
          className="value"
          strokeWidth={stroke}
          stroke={`url(#${gradient})`}
          strokeDasharray={`${(v / 100) * c} ${c}`}
          transform={`rotate(-90 ${size / 2} ${size / 2})`}
        />
      </svg>
      <div className="sd-ring-center">{children}</div>
    </div>
  );
}

function Donut({ parts, children }: { parts: { value: number; color: string }[]; children: ReactNode }) {
  const size = 124;
  const stroke = 13;
  const r = size / 2 - stroke / 2 - 1;
  const c = 2 * Math.PI * r;
  const total = parts.reduce((s, p) => s + p.value, 0);
  // The filled arc is the score out of 100; each factor gets its share of it.
  const filled = Math.min(1, total / 100) * c;
  const segments = parts.reduce<{ len: number; offset: number; color: string }[]>((acc, p) => {
    const prev = acc.at(-1);
    const offset = prev ? prev.offset + prev.len : 0;
    acc.push({ len: total > 0 ? (p.value / total) * filled : 0, offset, color: p.color });
    return acc;
  }, []);
  return (
    <div className="sd-ring sd-donut" style={{ width: size, height: size }}>
      <svg width={size} height={size} viewBox={`0 0 ${size} ${size}`} aria-hidden="true">
        <circle cx={size / 2} cy={size / 2} r={r} className="track" strokeWidth={stroke} />
        {segments.map((s, i) => (
          <circle
            key={i}
            cx={size / 2}
            cy={size / 2}
            r={r}
            fill="none"
            stroke={s.color}
            strokeWidth={stroke}
            strokeDasharray={`${Math.max(0, s.len - 1.5)} ${c}`}
            strokeDashoffset={-s.offset}
            transform={`rotate(-90 ${size / 2} ${size / 2})`}
          />
        ))}
      </svg>
      <div className="sd-ring-center">{children}</div>
    </div>
  );
}

function Card({
  title,
  aside,
  info,
  className,
  children,
}: {
  title: string;
  aside?: ReactNode;
  info?: boolean;
  className?: string;
  children: ReactNode;
}) {
  return (
    <section className={`sd-card ${className ?? ""}`} aria-label={title}>
      <header className="sd-card-head">
        <h2>
          {title}
          {info && <Info size={12} className="sd-info" />}
        </h2>
        {aside}
      </header>
      {children}
    </section>
  );
}
