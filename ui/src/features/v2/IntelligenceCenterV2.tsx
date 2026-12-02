import { useMemo, useState, type CSSProperties } from "react";
import {
  ArrowRight,
  ArrowUpRight,
  BrainCircuit,
  CheckCircle2,
  CircleDashed,
  CircleHelp,
  Database,
  MessageCircle,
  RefreshCw,
  Send,
  ShieldAlert,
  Sparkles,
  Wifi,
  WifiOff,
  XCircle,
} from "lucide-react";
import {
  useAsk,
  useDiscovery,
  useFeedMonitorStatus,
  useFreshness,
  useIntradayOpportunities,
  useMarketOverview,
  useSelection,
} from "@/api/queries";
import { formatIndex, signedPct } from "./market-format";
import "./intelligence-center-v2.css";

const marketStatusText = {
  PRE_OPEN: "Pre-open",
  OPEN: "Market open",
  CLOSED: "Market closed",
  NON_TRADING_DAY: "Market holiday",
  UNKNOWN: "Calendar not loaded",
} as const;

/** A small line of closes, oldest first; colour by direction over the window. */
function Sparkline({ values, label }: { values: number[]; label: string }) {
  if (values.length < 2) return null;
  const min = Math.min(...values);
  const max = Math.max(...values);
  const span = max - min || 1;
  const points = values
    .map(
      (v, i) =>
        `${((i / (values.length - 1)) * 100).toFixed(1)},${(28 - ((v - min) / span) * 26).toFixed(1)}`,
    )
    .join(" ");
  const up = (values.at(-1) ?? 0) >= (values[0] ?? 0);
  return (
    <svg
      className={`ic-spark ${up ? "up" : "down"}`}
      viewBox="0 0 100 30"
      preserveAspectRatio="none"
      role="img"
      aria-label={`${label}: last ${values.length} sessions`}
    >
      <polyline points={points} fill="none" />
    </svg>
  );
}

const prompts = [
  "Summarise the latest market regime evidence",
  "Explain the highest-ranked opportunity",
  "What data is missing from today's research?",
];
const number = (value: number | null | undefined, digits = 1) =>
  value == null || !Number.isFinite(value) ? "—" : value.toFixed(digits);
const shortTime = (value: string | null | undefined) =>
  value
    ? new Date(value).toLocaleString("en-IN", {
        dateStyle: "medium",
        timeStyle: "short",
        timeZone: "Asia/Kolkata",
      })
    : "Not reported";

export function IntelligenceCenter() {
  const selection = useSelection(500);
  const discovery = useDiscovery(30);
  const intraday = useIntradayOpportunities();
  const freshness = useFreshness();
  const feed = useFeedMonitorStatus();
  const overview = useMarketOverview();
  const ov = overview.data;
  const ask = useAsk();
  const [filter, setFilter] = useState("ALL");
  const [selectedSymbol, setSelectedSymbol] = useState<string | null>(null);
  const [question, setQuestion] = useState("");
  const [answer, setAnswer] = useState("");

  const candidates = useMemo(() => discovery.data?.candidates ?? [], [discovery.data?.candidates]);
  const visible = useMemo(() => {
    if (filter === "ALL") return candidates;
    return candidates.filter((candidate) =>
      candidate.strategyPatterns.some((pattern) => pattern.toUpperCase().includes(filter)),
    );
  }, [candidates, filter]);
  const selected =
    candidates.find((candidate) => candidate.symbol === selectedSymbol) ?? visible[0] ?? candidates[0];
  const regime = selection.data?.regime;
  const regimeName = ov?.regime.label ?? regime?.regime ?? "UNAVAILABLE";
  const sourceAsOf = ov?.session ?? discovery.data?.asOf ?? selection.data?.asOf ?? null;
  const ringPct = ov && ov.regime.known > 0 ? (ov.regime.met / ov.regime.known) * 100 : 0;
  const feedState = feed.data?.feed.state ?? "UNAVAILABLE";

  const askAura = async (value: string) => {
    const prompt = value.trim();
    if (!prompt || ask.isPending) return;
    setQuestion("");
    setAnswer("");
    const context = [
      "You are AuraTrade's read-only Indian equity research assistant. Never invent market facts, prices, news or recommendations.",
      `Selection as of: ${selection.data?.asOf ?? "unavailable"}; regime: ${regimeName}; evidence: ${regime?.evidence ?? "unavailable"}.`,
      `Discovery as of: ${discovery.data?.asOf ?? "unavailable"}; evaluated: ${discovery.data?.evaluated ?? "unavailable"}; discovered: ${discovery.data?.discovered ?? "unavailable"}.`,
      `Top candidates: ${
        candidates
          .slice(0, 8)
          .map(
            (c) =>
              `${c.symbol} score ${c.discoveryScore}; factors ${c.availableFactors.map((x) => x.id).join(",")}; unavailable ${c.unavailableFactors.join(",")}`,
          )
          .join("; ") || "unavailable"
      }.`,
      `Intraday signals available: ${intraday.data?.length ?? "unavailable"}.`,
      `Market overview (end of day ${ov?.session ?? "unavailable"}): ${ov?.story.body ?? "unavailable"}`,
      `Regime conditions: ${
        ov?.regime.conditions
          .map((c) => `${c.label}: ${c.met == null ? "unknown" : c.met ? "met" : "not met"} (${c.evidence})`)
          .join("; ") ?? "unavailable"
      }.`,
      `Question: ${prompt}`,
      "Separate verified inputs from missing information. Research only; do not place or imply orders.",
    ].join("\n");
    try {
      const result = await ask.mutateAsync(context);
      setAnswer(result.text);
    } catch (error) {
      setAnswer(`Aura AI is unavailable: ${error instanceof Error ? error.message : "request failed"}`);
    }
  };

  const sourceStatus = [
    {
      label: "Market overview",
      state: overview.isError ? "ERROR" : overview.isPending ? "LOADING" : "AVAILABLE",
      detail: ov
        ? `EOD ${ov.session} · ${ov.indices.filter((q) => q.loaded).length + ov.sectors.filter((s) => s.loaded).length} indices · ${ov.source}`
        : "No market overview response",
    },
    {
      label: "Selection engine",
      state: selection.isError ? "ERROR" : selection.isPending ? "LOADING" : "AVAILABLE",
      detail: selection.data
        ? `${selection.data.evaluated} evaluated · ${selection.data.passing} passing`
        : "No selection response",
    },
    {
      label: "Opportunity discovery",
      state: discovery.isError ? "ERROR" : discovery.isPending ? "LOADING" : "AVAILABLE",
      detail: discovery.data
        ? `${discovery.data.discovered} candidates · ${discovery.data.source}`
        : "No discovery response",
    },
    {
      label: "Market feed",
      state: feed.isError ? "ERROR" : feed.isPending ? "LOADING" : feedState,
      detail: feed.data
        ? `${feed.data.feed.ticksLastMinute} ticks/min · ${feed.data.feed.activeSubscriptions} subscriptions`
        : "No feed status response",
    },
    {
      label: "EOD freshness",
      state: freshness.isError ? "ERROR" : freshness.isPending ? "LOADING" : "AVAILABLE",
      detail: freshness.data
        ? `${freshness.data.shares.current}/${freshness.data.shares.total} shares current · ${freshness.data.shares.noData} without data`
        : "No freshness response",
    },
  ];

  return (
    <main className="ic-main ic-dynamic ic-reference">
      <div className="ic-heading">
        <div className="ic-heading-mark">
          <BrainCircuit size={23} />
        </div>
        <div>
          <h1>Intelligence Center</h1>
          <p>AI-powered market insights. Systematic strategies. Smarter decisions.</p>
        </div>
        <div className="ic-heading-right">
          <span>End of day</span>
          <span>{sourceAsOf ?? "Awaiting backend data"}</span>
          <b className={`ic-heading-status ${ov?.market === "OPEN" ? "" : "is-closed"}`}>
            <i />
            {ov
              ? marketStatusText[ov.market]
              : regimeName === "UNAVAILABLE"
                ? "Regime unavailable"
                : "Evidence available"}
          </b>
          <q>Evidence first. Decisions with discipline.</q>
        </div>
      </div>

      <section className="ic-overview ic-reference-overview">
        <article className="ic-panel ic-regime">
          <div className="ic-panel-head">
            <b>
              MARKET REGIME <CircleHelp size={13} />
            </b>
            <span className="ic-data-pill">
              {overview.isError ? "ERROR" : overview.isPending ? "LOADING" : "EOD"}
            </span>
          </div>
          <h2
            className={`ic-regime-label ${regimeName === "BEARISH" ? "bearish" : regimeName === "SIDEWAYS" ? "sideways" : ""}`}
            title={ov?.regime.evidence ?? regime?.evidence}
          >
            {regimeName}
          </h2>
          <div className="ic-confidence">
            <span>Conditions met</span>
            <div>
              <b>{ov ? `${ov.regime.met} / ${ov.regime.known}` : "—"}</b>
              <div className="ic-bars">
                {(ov?.regime.conditions ?? []).map((c) => (
                  <i key={c.id} className={c.met == null ? "unknown" : c.met ? "met" : "unmet"} />
                ))}
              </div>
            </div>
          </div>
          <div className="ic-regime-bottom">
            <div
              className="ic-reference-ring"
              style={{ "--ring": `${ringPct.toFixed(0)}%` } as CSSProperties}
              title="Share of conditions with data that hold; a count, not a probability"
            >
              <strong>{ov && ov.regime.known > 0 ? `${ringPct.toFixed(0)}%` : "—"}</strong>
              <small>of checks</small>
            </div>
            {ov ? (
              <ul className="ic-conditions">
                {ov.regime.conditions.map((c) => (
                  <li
                    key={c.id}
                    title={c.evidence}
                    className={c.met == null ? "unknown" : c.met ? "met" : "unmet"}
                  >
                    {c.met == null ? (
                      <CircleDashed size={14} />
                    ) : c.met ? (
                      <CheckCircle2 size={14} />
                    ) : (
                      <XCircle size={14} />
                    )}
                    {c.label}
                  </li>
                ))}
              </ul>
            ) : (
              <ul>
                <li>
                  <CircleDashed size={14} />
                  {overview.isError ? "Market overview unavailable." : "Loading regime conditions…"}
                </li>
              </ul>
            )}
          </div>
          <small className="ic-reference-source">
            NIFTY rules (ADR 0048) · conditions are a count, not a probability · EOD {ov?.session ?? "—"}
          </small>
        </article>

        <article className="ic-panel ic-story ic-reference-story">
          <div
            className={`ic-bull ${regimeName === "BEARISH" ? "ic-bear" : ""}`}
            role="img"
            aria-label={regimeName === "BEARISH" ? "Bear market illustration" : "Bull market illustration"}
          />
          <div className="ic-story-copy">
            <div className="ic-story-top">
              <b>Today&apos;s Market Story</b>
              <span title="Written by code from the numbers on this page; no language model">
                Computed from EOD data
              </span>
              <ShieldAlert size={15} />
            </div>
            <h2>
              {ov?.story.headline ??
                (overview.isError ? "Market story unavailable" : "Loading the market story…")}
            </h2>
            <p>
              {ov?.story.body ??
                (overview.isError
                  ? "The market overview endpoint did not respond. Index and breadth evidence is needed for the story."
                  : "")}
            </p>
            <div className="ic-story-tags">
              {(ov?.story.tags ?? []).map((tag) => (
                <span key={tag.label} className={`tone-${tag.tone}`}>
                  {tag.label}
                </span>
              ))}
            </div>
          </div>
        </article>

        <article className="ic-panel ic-engine">
          <div className="ic-panel-head">
            <b>
              OPPORTUNITY ENGINE <CircleHelp size={13} />
            </b>
            <span className="ic-data-pill">BACKEND</span>
          </div>
          {[
            { value: discovery.data?.evaluated, label: "Stocks evaluated", tone: "mint" },
            { value: discovery.data?.discovered, label: "Qualified candidates", tone: "orange" },
            { value: selection.data?.passing, label: "Selection passing", tone: "purple" },
            { value: intraday.data?.length, label: "Intraday signals", tone: "blue" },
          ].map((metric) => (
            <div className="ic-engine-row" key={metric.label}>
              <span className={`ic-icon ${metric.tone}`}>
                <Database size={17} />
              </span>
              <div>
                <b>{metric.value ?? "—"}</b>
                <small>{metric.label}</small>
              </div>
              <div className="ic-progress">
                <small>{metric.value == null ? "N/A" : "Reported"}</small>
                <i>
                  <span style={{ width: metric.value == null ? "0%" : "100%" }} />
                </i>
              </div>
            </div>
          ))}
          <small className="ic-reference-source">
            Discovery: {discovery.data?.source ?? "not available"} · {shortTime(discovery.data?.asOf)}
          </small>
        </article>

        <article className="ic-panel ic-indices ic-reference-indices">
          <div className="ic-panel-head">
            <b>KEY INDICES</b>
            <ShieldAlert size={15} />
          </div>
          {(ov?.indices ?? []).map((q) => (
            <div className="ic-index ic-index-live" key={q.symbol}>
              <div>
                <small>{q.label}</small>
                <div>
                  <b>{q.close != null ? formatIndex(q.close) : "—"}</b>
                  {q.changePct != null ? (
                    <em className={q.changePct >= 0 ? "" : "down"}>{signedPct(q.changePct)}</em>
                  ) : (
                    <em className="ic-index-unavailable">Not loaded</em>
                  )}
                </div>
              </div>
              <Sparkline values={q.spark} label={q.label} />
            </div>
          ))}
          {!ov && (
            <div className="ic-index">
              <small>{overview.isError ? "Market overview unavailable" : "Loading indices…"}</small>
            </div>
          )}
          <small className="ic-reference-source">End-of-day closes · {ov?.session ?? "—"}</small>
        </article>
      </section>

      <section className="ic-middle ic-reference-middle">
        <article className="ic-panel ic-opportunities">
          <div className="ic-section-head">
            <h2>
              Top Opportunities <ArrowRight size={15} />
            </h2>
            <div className="ic-filters">
              {(
                [
                  ["ALL", "All"],
                  ["BREAKOUT", "Breakouts"],
                  ["MOMENTUM", "Momentum"],
                  ["RELATIVE", "Relative strength"],
                ] as const
              ).map(([value, label]) => (
                <button
                  key={value}
                  className={filter === value ? "selected" : ""}
                  onClick={() => {
                    setFilter(value);
                  }}
                >
                  {label}
                </button>
              ))}
            </div>
            <button
              className="ic-link"
              onClick={() => {
                void discovery.refetch();
                void selection.refetch();
              }}
            >
              <RefreshCw size={13} /> Refresh
            </button>
          </div>
          {discovery.isPending ? (
            <div className="ic-dynamic-empty">Loading discovery candidates…</div>
          ) : discovery.isError ? (
            <div className="ic-dynamic-empty is-error">
              Discovery endpoint unavailable in this runtime/profile.
            </div>
          ) : visible.length === 0 ? (
            <div className="ic-dynamic-empty">No candidates returned for this filter.</div>
          ) : (
            <div className="ic-stock-grid ic-reference-stock-grid">
              {visible.slice(0, 5).map((candidate, index) => (
                <button
                  key={candidate.symbol}
                  className={`ic-stock-card ${index % 2 ? "blue" : "mint"} ${selected?.symbol === candidate.symbol ? "chosen" : ""}`}
                  onClick={() => {
                    setSelectedSymbol(candidate.symbol);
                  }}
                >
                  <div className="ic-stock-title">
                    <span className="ic-stock-logo">{candidate.symbol.slice(0, 1)}</span>
                    <span>
                      <b>{candidate.symbol}</b>
                      <small>{candidate.name}</small>
                    </span>
                    <strong>#{index + 1}</strong>
                  </div>
                  <div className="ic-reference-score">
                    <small>Discovery score</small>
                    <b>{number(candidate.discoveryScore, 1)}</b>
                  </div>
                  <div className="ic-reference-factor-bars">
                    {candidate.availableFactors.slice(0, 4).map((factor) => (
                      <span key={factor.id}>
                        <i />
                        <small>{factor.id}</small>
                        <b>{number(factor.score, 0)}</b>
                      </span>
                    ))}
                  </div>
                  <div className="ic-stock-tags">
                    {candidate.strategyPatterns.slice(0, 3).map((tag) => (
                      <span key={tag}>{tag}</span>
                    ))}
                  </div>
                  <div className="ic-stock-foot">
                    <b>{candidate.availableFactors.length} evidence factors</b>
                    <span>
                      Inspect <ArrowUpRight size={12} />
                    </span>
                  </div>
                </button>
              ))}
            </div>
          )}
          <small className="ic-dynamic-footnote">
            Ranked from OHLCV discovery output · No live prices or intraday sparklines are inferred ·{" "}
            {discovery.data ? `As of ${discovery.data.asOf}` : "Awaiting snapshot"}
          </small>
          {selected && (
            <div className="ic-reference-selected">
              <b>{selected.symbol} · Evidence detail</b>
              <span>
                {selected.availableFactors
                  .map((factor) => `${factor.id}: ${factor.evidence}`)
                  .join("  ·  ") || "No factor evidence returned"}
              </span>
              <small>Unavailable: {selected.unavailableFactors.join(", ") || "None reported"}</small>
            </div>
          )}
        </article>

        <aside className="ic-panel ic-copilot">
          <div className="ic-copilot-title">
            <span>
              <Sparkles size={20} />
            </span>
            <div>
              <b>
                Aura AI <i>READ ONLY</i>
              </b>
              <small>Evidence-aware research copilot</small>
            </div>
          </div>
          <div className="ic-prompts">
            {prompts.map((prompt) => (
              <button key={prompt} onClick={() => void askAura(prompt)}>
                <MessageCircle size={13} />
                {prompt}
              </button>
            ))}
          </div>
          {answer && <div className="ic-answer">{answer}</div>}
          {ask.isPending && (
            <div className="ic-answer">Aura AI is analysing the supplied backend snapshot…</div>
          )}
          <form
            className="ic-ask"
            onSubmit={(event) => {
              event.preventDefault();
              void askAura(question);
            }}
          >
            <input
              placeholder="Ask Aura anything…"
              value={question}
              onChange={(event) => {
                setQuestion(event.target.value);
              }}
            />
            <button aria-label="Send question" disabled={!question.trim() || ask.isPending}>
              <Send size={15} />
            </button>
          </form>
          <small className="ic-reference-source">
            Research only · No orders are placed from this screen.
          </small>
        </aside>
      </section>

      <section className="ic-bottom ic-reference-bottom">
        <article className="ic-panel ic-strategies">
          <div className="ic-section-head">
            <h2>
              Strategy Activity <span className="ic-data-pill">SELECTION</span>
            </h2>
          </div>
          {selection.data?.approvedStrategies.length ? (
            <div className="ic-reference-strategy-list">
              {selection.data.approvedStrategies.map((strategy) => {
                const evaluations = selection.data.shortlist.flatMap((candidate) =>
                  candidate.evaluations.filter((evaluation) => evaluation.strategy === strategy),
                );
                const passed = evaluations.filter((evaluation) => evaluation.status === "PASSED").length;
                return (
                  <div key={strategy}>
                    <span>{strategy}</span>
                    <b>
                      {passed} / {evaluations.length}
                    </b>
                    <small>Passing in returned shortlist</small>
                  </div>
                );
              })}
            </div>
          ) : (
            <div className="ic-dynamic-empty">
              No approved strategies returned. Historical returns, win rate, drawdown and strategy health
              scores are not exposed by this API.
            </div>
          )}
        </article>
        <article className="ic-panel ic-sectors">
          <div className="ic-section-head">
            <h2>Market Breadth &amp; Sector Leadership</h2>
            <ShieldAlert size={15} />
          </div>
          {ov ? (
            <div className="ic-sector-breadth">
              <div className="ic-sector-list" aria-label="Sector indices, one-session change">
                {(() => {
                  const loaded = ov.sectors.filter((s) => s.loaded && s.changePct != null);
                  const scale = Math.max(0.5, ...loaded.map((s) => Math.abs(s.changePct ?? 0)));
                  return ov.sectors.map((s) => (
                    <div
                      key={s.symbol}
                      className="ic-sector-row"
                      title={`${s.symbol} · 5 sessions ${s.change5Pct != null ? signedPct(s.change5Pct) : "—"} · ${s.aboveEma50 == null ? "EMA50 n/a" : s.aboveEma50 ? "above EMA50" : "below EMA50"}`}
                    >
                      <span>{s.label}</span>
                      <b className={s.changePct == null ? "" : s.changePct >= 0 ? "up" : "down"}>
                        {s.changePct != null ? signedPct(s.changePct) : "Not loaded"}
                      </b>
                      <i>
                        <span
                          className={s.changePct != null && s.changePct < 0 ? "down" : "up"}
                          style={{
                            width: `${s.changePct == null ? 0 : (Math.abs(s.changePct) / scale) * 100}%`,
                          }}
                        />
                      </i>
                    </div>
                  ));
                })()}
              </div>
              {ov.breadth ? (
                <div className="ic-breadth">
                  <b>Market breadth</b>
                  <div
                    className="ic-breadth-ring"
                    style={{ "--adv": `${ov.breadth.advancingPct}%` } as CSSProperties}
                    role="img"
                    aria-label={`${ov.breadth.advancingPct}% of shares advancing`}
                  >
                    <strong>{ov.breadth.advancingPct.toFixed(0)}%</strong>
                    <small>Advancing</small>
                  </div>
                  <div className="ic-breadth-counts">
                    <span className="up">{ov.breadth.advances} Advances</span>
                    <span className="down">{ov.breadth.declines} Declines</span>
                  </div>
                  <small>
                    {ov.breadth.aboveSma50Pct.toFixed(1)}% above 50-day average · {ov.breadth.unchanged}{" "}
                    unchanged
                  </small>
                </div>
              ) : (
                <div className="ic-breadth">
                  <b>Market breadth</b>
                  <small>No share candles for {ov.session}.</small>
                </div>
              )}
            </div>
          ) : (
            <div className="ic-dynamic-empty">
              {overview.isError ? "Market overview unavailable." : "Loading sectors and breadth…"}
            </div>
          )}
        </article>
      </section>

      <section className="ic-reference-data-strip">
        <div className="ic-reference-data-heading">
          <div>
            <span className="ic-eyebrow">PLATFORM OBSERVABILITY</span>
            <b>Data sources &amp; freshness</b>
          </div>
          <span className={feed.data?.feed.state === "STREAMING" ? "is-good" : "is-neutral"}>
            {feedState}
          </span>
        </div>
        <div className="ic-dynamic-source-grid">
          {sourceStatus.map((item) => (
            <div className="ic-dynamic-source" key={item.label}>
              <span
                className={
                  item.state === "AVAILABLE" || item.state === "STREAMING"
                    ? "is-good"
                    : item.state === "ERROR"
                      ? "is-bad"
                      : "is-neutral"
                }
              >
                <i />
                {item.state}
              </span>
              <b>{item.label}</b>
              <small>{item.detail}</small>
            </div>
          ))}
        </div>
        <div className="ic-reference-feed-meta">
          <span>
            <Wifi size={13} /> Last tick: {shortTime(feed.data?.feed.lastTickAt)}
          </span>
          <span>
            <WifiOff size={13} /> Active subscriptions: {feed.data?.feed.activeSubscriptions ?? "—"}
          </span>
          <span>
            {" "}
            NIFTY 500 mapping: {feed.data?.nifty500.state ?? "—"} (
            {feed.data ? `${feed.data.nifty500.mappedSubscriptions}/${feed.data.nifty500.constituents}` : "—"}
            )
          </span>
          <span> EOD sessions behind: {freshness.data?.sessionsBehind ?? "—"}</span>
        </div>
      </section>
      <div className="ic-demo-note">
        <CheckCircle2 size={12} /> Connected panels use backend responses. Unavailable market inputs are
        intentionally not simulated.{ov ? ` ${ov.caveats.join(" ")}` : ""}
      </div>
    </main>
  );
}
