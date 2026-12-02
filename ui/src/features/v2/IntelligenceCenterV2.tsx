import { useMemo, useState } from "react";
import {
  ArrowRight,
  ArrowUpRight,
  BrainCircuit,
  CheckCircle2,
  CircleHelp,
  Database,
  MessageCircle,
  RefreshCw,
  Send,
  ShieldAlert,
  Sparkles,
  Wifi,
  WifiOff,
} from "lucide-react";
import {
  useAsk,
  useDiscovery,
  useFeedMonitorStatus,
  useFreshness,
  useIntradayOpportunities,
  useSelection,
} from "@/api/queries";
import "./intelligence-center-v2.css";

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
  const regimeName = regime?.regime ?? "UNAVAILABLE";
  const sourceAsOf = discovery.data?.asOf ?? selection.data?.asOf ?? null;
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
          <span>Research snapshot</span>
          <span>{sourceAsOf ?? "Awaiting backend data"}</span>
          <b className="ic-heading-status">
            <i />
            {regimeName === "UNAVAILABLE" ? "Regime unavailable" : "Evidence available"}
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
              {selection.isError ? "ERROR" : selection.isPending ? "LOADING" : "BACKEND"}
            </span>
          </div>
          <h2 className={`ic-regime-label ${regimeName === "BEARISH" ? "bearish" : ""}`}>{regimeName}</h2>
          <div className="ic-confidence">
            <span>Model score</span>
            <div>
              <b>{number(regime?.score, 1)}</b>
              <div className="ic-bars">
                <i />
                <i />
                <i />
                <i />
                <i />
              </div>
            </div>
          </div>
          <div className="ic-regime-bottom">
            <div className="ic-reference-ring">
              <strong>{regime ? number(regime.score, 0) : "—"}</strong>
              <small>Score</small>
            </div>
            <ul>
              {(regime?.evidence
                ? [regime.evidence]
                : [
                    "No regime evidence returned by selection service.",
                    "Confidence and supporting conditions are not available.",
                  ]
              ).map((item) => (
                <li key={item}>
                  <CheckCircle2 size={14} />
                  {item}
                </li>
              ))}
            </ul>
          </div>
          <small className="ic-reference-source">
            Source: {selection.data?.source ?? "not reported"} · {shortTime(selection.data?.asOf)}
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
              <b>Market Intelligence Brief</b>
              <span>Evidence status</span>
              <ShieldAlert size={15} />
            </div>
            <h2>
              {regimeName === "UNAVAILABLE"
                ? "Market narrative awaiting verified evidence"
                : `${regimeName === "BULLISH" ? "Constructive" : regimeName === "BEARISH" ? "Defensive" : "Mixed"} regime signal detected`}
            </h2>
            <p>
              {regime?.evidence ??
                "The current API provides a regime label and score only when a selection snapshot is available. A verified cross-market narrative requires index, breadth, sector, news and macro evidence; those inputs are not yet connected."}
            </p>
            <div className="ic-story-tags">
              <span>{regimeName}</span>
              <span>Selection snapshot</span>
              <span className="warn">Narrative synthesis pending</span>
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
            { value: discovery.data?.discovered, label: "Discovered candidates", tone: "orange" },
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
          {["NIFTY 50", "BANK NIFTY", "NIFTY MIDCAP 100", "INDIA VIX"].map((name) => (
            <div className="ic-index" key={name}>
              <small>{name}</small>
              <div>
                <b>—</b>
                <em className="ic-index-unavailable">Not connected</em>
              </div>
              <small>Verified quote unavailable</small>
            </div>
          ))}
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
          <div className="ic-reference-unavailable-grid">
            <div>
              <b>Sector leadership</b>
              <strong>Not available</strong>
              <small>Requires verified sector index candles and effective-dated sector mappings.</small>
            </div>
            <div>
              <b>Market breadth</b>
              <strong>Not available</strong>
              <small>
                Requires constituent-level advances, declines and unchanged counts for a common timestamp.
              </small>
            </div>
          </div>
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
        intentionally not simulated.
      </div>
    </main>
  );
}
