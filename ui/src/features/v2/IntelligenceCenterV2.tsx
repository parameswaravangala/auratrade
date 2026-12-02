import { useMemo, useState } from "react";
import {
  ArrowDownRight, ArrowUpRight, BrainCircuit, CheckCircle2, CircleHelp,
  Clock3, Database, MessageCircle, RefreshCw, Send, ShieldAlert, Sparkles,
  TrendingUp, Wifi, WifiOff,
} from "lucide-react";
import {
  useAsk, useDiscovery, useFeedMonitorStatus, useFreshness,
  useIntradayOpportunities, useSelection,
} from "@/api/queries";
import "./intelligence-center-v2.css";

const suggestedQuestions = [
  "Summarise the latest market regime evidence",
  "Explain the highest-ranked opportunity",
  "What data is missing from today's research?",
];

const number = (value: number | null | undefined, digits = 2) =>
  value == null || !Number.isFinite(value) ? "—" : value.toFixed(digits);
const signedPct = (value: number | null | undefined) =>
  value == null || !Number.isFinite(value) ? "—" : `${value > 0 ? "+" : ""}${value.toFixed(2)}%`;
const shortTime = (value: string | null | undefined) =>
  value ? new Date(value).toLocaleString("en-IN", { dateStyle: "medium", timeStyle: "short", timeZone: "Asia/Kolkata" }) : "Not reported";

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

  const candidates = discovery.data?.candidates ?? [];
  const visibleCandidates = useMemo(() => {
    if (filter === "ALL") return candidates;
    return candidates.filter((candidate) => candidate.strategyPatterns.some((pattern) => pattern.toUpperCase().includes(filter)));
  }, [candidates, filter]);
  const selectedCandidate = candidates.find((candidate) => candidate.symbol === selectedSymbol) ?? candidates[0];
  const regime = selection.data?.regime;
  const feedState = feed.data?.feed.state ?? "UNAVAILABLE";
  const feedStreaming = feed.data?.feed.state === "STREAMING";
  const discoveryError = discovery.isError;
  const selectionError = selection.isError;

  const submitQuestion = async (value: string) => {
    const prompt = value.trim();
    if (!prompt || ask.isPending) return;
    setQuestion("");
    setAnswer("");
    const context = [
      "You are AuraTrade's read-only Indian equity research assistant. Do not invent market facts, prices, news, or recommendations.",
      `Selection as of: ${selection.data?.asOf ?? "unavailable"}; regime: ${regime?.regime ?? "unavailable"}; regime evidence: ${regime?.evidence ?? "unavailable"}.`,
      `Discovery as of: ${discovery.data?.asOf ?? "unavailable"}; evaluated: ${discovery.data?.evaluated ?? "unavailable"}; discovered: ${discovery.data?.discovered ?? "unavailable"}.`,
      `Top candidates: ${candidates.slice(0, 8).map((c) => `${c.symbol} score ${c.discoveryScore}; factors ${c.availableFactors.map((f) => f.id).join(",")}; unavailable ${c.unavailableFactors.join(",")}`).join("; ") || "unavailable"}.`,
      `Live intraday signals available: ${intraday.data?.length ?? "unavailable"}.`,
      `User question: ${prompt}`,
      "Separate verified inputs from missing information. This is research only; do not place or imply orders.",
    ].join("\n");
    try {
      const result = await ask.mutateAsync(context);
      setAnswer(result.text);
    } catch (error) {
      setAnswer(`Aura AI is unavailable: ${error instanceof Error ? error.message : "request failed"}`);
    }
  };

  const sourceAsOf = discovery.data?.asOf ?? selection.data?.asOf ?? null;
  const statusItems = [
    { label: "Selection engine", state: selection.isError ? "ERROR" : selection.isPending ? "LOADING" : "AVAILABLE", detail: selection.data ? `${selection.data.evaluated} evaluated · ${selection.data.passing} passing` : "No selection response" },
    { label: "Opportunity discovery", state: discovery.isError ? "ERROR" : discovery.isPending ? "LOADING" : "AVAILABLE", detail: discovery.data ? `${discovery.data.discovered} candidates · ${discovery.data.source}` : "No discovery response" },
    { label: "Market feed", state: feed.isError ? "ERROR" : feed.isPending ? "LOADING" : feedState, detail: feed.data ? `${feed.data.feed.ticksLastMinute} ticks/min · ${feed.data.feed.activeSubscriptions} subscriptions` : "No feed status response" },
    { label: "EOD freshness", state: freshness.isError ? "ERROR" : freshness.isPending ? "LOADING" : "AVAILABLE", detail: freshness.data ? `${freshness.data.shares.current}/${freshness.data.shares.total} shares current · ${freshness.data.shares.noData} without data` : "No freshness response" },
  ];

  return (
    <main className="ic-main ic-dynamic">
      <section className="ic-dynamic-status" aria-label="Backend data status">
        <div className="ic-dynamic-status-head">
          <div><span className="ic-eyebrow">AURATRADE / MARKET INTELLIGENCE</span><h1><BrainCircuit size={24}/> Intelligence Center</h1><p>Evidence-led market context, ranked opportunities and system data quality.</p></div>
          <div className="ic-dynamic-asof"><Clock3 size={15}/><span>Research session</span><b>{sourceAsOf ?? "Awaiting backend data"}</b></div>
        </div>
        <div className="ic-dynamic-source-grid">
          {statusItems.map((item) => <div className="ic-dynamic-source" key={item.label}>
            <span className={item.state === "AVAILABLE" || item.state === "STREAMING" ? "is-good" : item.state === "ERROR" ? "is-bad" : "is-neutral"}><i/>{item.state}</span>
            <b>{item.label}</b><small>{item.detail}</small>
          </div>)}
        </div>
      </section>

      <section className="ic-dynamic-top">
        <article className="ic-panel ic-dynamic-regime">
          <header><span className="ic-eyebrow">MARKET REGIME</span><CircleHelp size={14}/></header>
          <div className={regime?.regime === "BULLISH" ? "ic-dynamic-regime-value positive" : regime?.regime === "BEARISH" ? "ic-dynamic-regime-value negative" : "ic-dynamic-regime-value"}>{regime?.regime ?? "UNAVAILABLE"}</div>
          <div className="ic-dynamic-score"><span>Model score</span><b>{regime ? number(regime.score, 1) : "—"}</b></div>
          <p>{regime?.evidence ?? (selectionError ? "Selection service did not return a regime." : "Waiting for a valid regime snapshot.")}</p>
          <small>Source: {selection.data?.source ?? "not reported"} · As of {selection.data?.asOf ?? "—"}</small>
        </article>
        <article className="ic-panel ic-dynamic-engine">
          <header><span className="ic-eyebrow">OPPORTUNITY ENGINE</span><span className="ic-dynamic-live"><i/> Backend-derived</span></header>
          <div className="ic-dynamic-kpis">
            <div><b>{discovery.data?.evaluated ?? "—"}</b><span>Stocks evaluated</span></div>
            <div><b>{discovery.data?.discovered ?? "—"}</b><span>Discovered candidates</span></div>
            <div><b>{selection.data?.passing ?? "—"}</b><span>Selection passing</span></div>
            <div><b>{intraday.data?.length ?? "—"}</b><span>Intraday signals</span></div>
          </div>
          <p>{discovery.data ? `Discovery source: ${discovery.data.source} · Session: ${discovery.data.asOf}` : discoveryError ? "Discovery endpoint unavailable in this runtime/profile." : "Loading discovery results…"}</p>
        </article>
        <article className="ic-panel ic-dynamic-unavailable">
          <header><span className="ic-eyebrow">LIVE INDEX QUOTES</span><ShieldAlert size={16}/></header>
          <b>Not supplied by current dashboard APIs</b>
          <p>Index LTP, change, intraday range and timestamp will appear when an index-quote endpoint and verified feed mapping are implemented.</p>
          <small>Do not treat EOD candles or feed connectivity as live index quotes.</small>
        </article>
      </section>

      <section className="ic-dynamic-workspace">
        <article className="ic-panel ic-dynamic-opportunities">
          <div className="ic-dynamic-panel-head"><div><span className="ic-eyebrow">RANKED RESEARCH</span><h2>Opportunity Radar</h2><p>OHLCV discovery candidates · not trade approvals</p></div><button onClick={() => { void discovery.refetch(); void selection.refetch(); }}><RefreshCw size={14}/> Refresh</button></div>
          <div className="ic-dynamic-filters">
            {[["ALL","All patterns"],["BREAKOUT","Breakout"],["MOMENTUM","Momentum"],["RELATIVE","Relative strength"]].map(([value,label]) => <button key={value} className={filter === value ? "selected" : ""} onClick={() => setFilter(value)}>{label}</button>)}
          </div>
          {discovery.isPending ? <div className="ic-dynamic-empty">Loading ranked candidates…</div> : discoveryError ? <div className="ic-dynamic-empty is-error">Opportunity discovery is unavailable. Check the backend dev profile and API response.</div> : visibleCandidates.length === 0 ? <div className="ic-dynamic-empty">No candidates returned for this filter and data snapshot.</div> :
            <div className="ic-dynamic-candidate-list">{visibleCandidates.slice(0, 12).map((candidate, index) => <button key={candidate.symbol} className={selectedCandidate?.symbol === candidate.symbol ? "active" : ""} onClick={() => setSelectedSymbol(candidate.symbol)}>
              <span className="ic-dynamic-rank">#{index + 1}</span><span className="ic-dynamic-company"><b>{candidate.symbol}</b><small>{candidate.name}</small></span><span className="ic-dynamic-candidate-score"><b>{number(candidate.discoveryScore, 1)}</b><small>Discovery score</small></span><span className="ic-dynamic-patterns">{candidate.strategyPatterns.length ? candidate.strategyPatterns.join(" · ") : "No pattern label"}</span><span className="ic-dynamic-arrow"><ArrowUpRight size={16}/></span>
            </button>)}</div>}
          {discovery.data && <small className="ic-dynamic-footnote">Evaluated {discovery.data.evaluated} · Discovered {discovery.data.discovered} · As of {discovery.data.asOf} · {discovery.data.source}</small>}
        </article>
        <aside className="ic-panel ic-dynamic-detail">
          <span className="ic-eyebrow">CANDIDATE EVIDENCE</span>
          {selectedCandidate ? <>
            <h2>{selectedCandidate.symbol}</h2><p>{selectedCandidate.name}</p>
            <div className="ic-dynamic-detail-score"><b>{number(selectedCandidate.discoveryScore, 1)}</b><span>Discovery score</span></div>
            <div className="ic-dynamic-factor-list">{selectedCandidate.availableFactors.map((factor) => <div key={factor.id}><span>{factor.id}</span><b>{number(factor.score, 1)}</b><small>{factor.evidence}</small></div>)}</div>
            <div className="ic-dynamic-metrics">
              <div><small>20D return</small><b>{signedPct(selectedCandidate.return20d)}</b></div>
              <div><small>60D return</small><b>{signedPct(selectedCandidate.return60d)}</b></div>
              <div><small>60D relative strength</small><b>{signedPct(selectedCandidate.relativeStrength60d)}</b></div>
              <div><small>Volume / 20D avg</small><b>{number(selectedCandidate.volumeRatio20d)}x</b></div>
              <div><small>RSI 14</small><b>{number(selectedCandidate.rsi14, 1)}</b></div>
              <div><small>Distance from 52W high</small><b>{signedPct(selectedCandidate.distanceFrom52wHigh)}</b></div>
            </div>
            <div className="ic-dynamic-missing"><b>Unavailable factors</b><span>{selectedCandidate.unavailableFactors.length ? selectedCandidate.unavailableFactors.join(", ") : "None reported by discovery scorer"}</span></div>
          </> : <div className="ic-dynamic-empty">Select a candidate to inspect its available factors and missing evidence.</div>}
        </aside>
      </section>

      <section className="ic-dynamic-bottom">
        <article className="ic-panel ic-dynamic-health">
          <header><div><span className="ic-eyebrow">DATA QUALITY</span><h2>Market data &amp; coverage</h2></div>{feedStreaming ? <Wifi size={17}/> : <WifiOff size={17}/>}</header>
          <div className="ic-dynamic-health-grid">
            <div><small>Feed state</small><b>{feedState}</b></div>
            <div><small>Last tick</small><b>{shortTime(feed.data?.feed.lastTickAt)}</b></div>
            <div><small>Active subscriptions</small><b>{feed.data?.feed.activeSubscriptions ?? "—"}</b></div>
            <div><small>NIFTY 500 mapping</small><b>{feed.data?.nifty500.state ?? "—"}</b></div>
            <div><small>Mapped / constituents</small><b>{feed.data ? `${feed.data.nifty500.mappedSubscriptions} / ${feed.data.nifty500.constituents}` : "—"}</b></div>
            <div><small>EOD sessions behind</small><b>{freshness.data?.sessionsBehind ?? "—"}</b></div>
          </div>
          <small className="ic-dynamic-footnote">Feed connectivity confirms transport status only; it does not prove complete market coverage or quote freshness.</small>
        </article>
        <article className="ic-panel ic-dynamic-strategy">
          <header><div><span className="ic-eyebrow">STRATEGY OBSERVABILITY</span><h2>Selection strategy activity</h2></div><Database size={17}/></header>
          {selection.data?.approvedStrategies.length ? <div className="ic-dynamic-strategy-list">{selection.data.approvedStrategies.map((strategy) => {
            const evaluations = selection.data?.shortlist.flatMap((candidate) => candidate.evaluations.filter((evaluation) => evaluation.strategy === strategy)) ?? [];
            const passed = evaluations.filter((evaluation) => evaluation.status === "PASS").length;
            return <div key={strategy}><span>{strategy}</span><b>{passed} / {evaluations.length} passing in shortlist</b></div>;
          })}</div> : <div className="ic-dynamic-empty">No approved strategies are configured in the current selection response. Historical returns, win rate and drawdown are not exposed by this endpoint.</div>}
        </article>
      </section>

      <section className="ic-panel ic-dynamic-copilot">
        <div className="ic-dynamic-copilot-heading"><span><Sparkles size={20}/></span><div><span className="ic-eyebrow">AURA AI / READ-ONLY</span><h2>Research copilot</h2><p>Questions are sent with the latest available backend snapshot. Missing data is explicitly identified.</p></div></div>
        <div className="ic-dynamic-prompts">{suggestedQuestions.map((prompt) => <button key={prompt} onClick={() => void submitQuestion(prompt)}><MessageCircle size={13}/>{prompt}</button>)}</div>
        {answer && <div className="ic-dynamic-answer">{answer}</div>}
        {ask.isPending && <div className="ic-dynamic-answer">Aura AI is analysing the supplied snapshot…</div>}
        <form className="ic-dynamic-ask" onSubmit={(event) => { event.preventDefault(); void submitQuestion(question); }}>
          <input value={question} onChange={(event) => setQuestion(event.target.value)} placeholder="Ask Aura about the current research snapshot…" />
          <button type="submit" disabled={!question.trim() || ask.isPending}><Send size={15}/> Ask Aura</button>
        </form>
        <small className="ic-dynamic-footnote">LLM responses are untrusted research text. They do not authorize trades or place orders.</small>
      </section>

      <div className="ic-demo-note"><CheckCircle2 size={12}/> Connected sections use backend responses. Index quotes, sector leadership, breadth, fundamentals, institutional flows and verified news are not yet available through the current APIs and are intentionally not simulated.</div>
    </main>
  );
}
