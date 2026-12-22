import { ApiError } from "@/api/client";
import { Link } from "@tanstack/react-router";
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
  useCopilotAsk,
  useFeedMonitorStatus,
  useFreshness,
  useIntradayOpportunities,
  useMarketOverview,
  useOpportunityBoard,
  useSelection,
  useStrategyHealth,
} from "@/api/queries";
import type { CopilotAnswer } from "@/api/schemas";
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

/** Card filters by discovery tag (ADR 0067); the board carries the best cards of every tag. */
const filterTags = {
  ALL: [],
  BREAKOUT: ["momentum-breakout"],
  PULLBACK: ["pullback-continuation"],
  MOMENTUM: ["52w-high-momentum"],
  RELATIVE: ["relative-strength-leadership"],
} as const satisfies Record<string, readonly string[]>;
type FilterKey = keyof typeof filterTags;
const filterLabels: [FilterKey, string][] = [
  ["ALL", "All"],
  ["BREAKOUT", "Breakouts"],
  ["PULLBACK", "Pullbacks"],
  ["MOMENTUM", "52w high"],
  ["RELATIVE", "Relative strength"],
];

const price = new Intl.NumberFormat("en-IN", { minimumFractionDigits: 2, maximumFractionDigits: 2 });

/** "▲ 3 ranks", "New today", or nothing when the previous session is unknown. */
function rankMove(card: { rankChange: number | null; newToday: boolean }) {
  if (card.newToday) return { text: "New today", tone: "new" };
  if (card.rankChange == null) return null;
  if (card.rankChange === 0) return { text: "Same rank", tone: "flat" };
  const n = Math.abs(card.rankChange);
  return card.rankChange > 0
    ? { text: `▲ ${n} rank${n === 1 ? "" : "s"}`, tone: "up" }
    : { text: `▼ ${n} rank${n === 1 ? "" : "s"}`, tone: "down" };
}

const prompts = [
  "Summarise today's market regime and breadth",
  "Explain the top-ranked opportunity and its tag evidence",
  "How are the strategies doing in the gate?",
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
  const board = useOpportunityBoard();
  const intraday = useIntradayOpportunities();
  const freshness = useFreshness();
  const feed = useFeedMonitorStatus();
  const overview = useMarketOverview();
  const ov = overview.data;
  const ask = useCopilotAsk();
  const health = useStrategyHealth();
  const [filter, setFilter] = useState<FilterKey>("ALL");
  const [selectedSymbol, setSelectedSymbol] = useState<string | null>(null);
  const [question, setQuestion] = useState("");
  const [answer, setAnswer] = useState<CopilotAnswer | null>(null);
  const [askError, setAskError] = useState("");

  const candidates = useMemo(() => board.data?.cards ?? [], [board.data?.cards]);
  const visible = useMemo(() => {
    const tags: readonly string[] = filterTags[filter];
    return tags.length === 0
      ? candidates
      : candidates.filter((card) => card.tags.some((tag) => tags.includes(tag)));
  }, [candidates, filter]);
  const selected =
    candidates.find((candidate) => candidate.symbol === selectedSymbol) ?? visible[0] ?? candidates[0];
  const regime = selection.data?.regime;
  const regimeName = ov?.regime.label ?? regime?.regime ?? "UNAVAILABLE";
  const sourceAsOf = ov?.session ?? board.data?.session ?? selection.data?.asOf ?? null;
  const ringPct = ov && ov.regime.known > 0 ? (ov.regime.met / ov.regime.known) * 100 : 0;
  const feedState = feed.data?.feed.state ?? "UNAVAILABLE";

  const askAura = async (value: string) => {
    const prompt = value.trim();
    if (!prompt || ask.isPending) return;
    setQuestion("");
    setAnswer(null);
    setAskError("");
    try {
      setAnswer(await ask.mutateAsync(prompt));
    } catch (error) {
      setAskError(`Aura AI is unavailable: ${error instanceof Error ? error.message : "request failed"}`);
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
      state:
        selection.error instanceof ApiError && selection.error.code === "FEATURE_DISABLED"
          ? "DISABLED"
          : selection.isError
            ? "ERROR"
            : selection.isPending
              ? "LOADING"
              : "AVAILABLE",
      detail: selection.data
        ? `${selection.data.evaluated} evaluated · ${selection.data.passing} passing`
        : selection.error instanceof ApiError && selection.error.code === "FEATURE_DISABLED"
          ? "Use Stock Matrix for stored research"
          : "No selection response",
    },
    {
      label: "Opportunity board",
      state: board.isError ? "ERROR" : board.isPending ? "LOADING" : "AVAILABLE",
      detail: board.data
        ? `${board.data.engine.qualified} qualified · EOD ${board.data.session} · ${board.data.source}`
        : "No opportunity board response",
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
          <p>Review market conditions and explore opportunities.</p>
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
          <Link className="workspaceLink" to="/v2/opportunities">
            Open radar <ArrowRight size={15} />
          </Link>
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
          <div aria-hidden="true" />
          <div className="ic-story-copy">
            <div className="ic-story-top">
              <b>Today&apos;s Market Story</b>
              <span title="Written by code from the numbers on this page; no language model">
                Computed from EOD data
              </span>
              <ShieldAlert size={15} />
            </div>
            <h2>
              {ov?.story.headline ||
                (overview.isError
                  ? "Market story unavailable"
                  : overview.isPending
                    ? "Loading the market story…"
                    : "Awaiting market data")}
            </h2>
            <p>
              {ov?.story.body ||
                (overview.isError
                  ? "We couldn’t load the market overview. Check Data Health for the latest session."
                  : overview.isPending
                    ? ""
                    : "The market summary will appear when index and breadth data are available.")}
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
      </section>

      <section className="ic-middle ic-reference-middle">
        <article className="ic-panel ic-opportunities">
          <div className="ic-section-head">
            <h2>
              Top Opportunities <ArrowRight size={15} />
            </h2>
            <div className="ic-filters">
              {filterLabels.map(([value, label]) => (
                <button
                  key={value}
                  className={filter === value ? "selected" : ""}
                  onClick={() => {
                    setFilter(value);
                  }}
                >
                  {label}
                  {value !== "ALL" && board.data && (
                    <small>
                      {" "}
                      {filterTags[value].reduce((n, t) => n + (board.data.engine.tagCounts[t] ?? 0), 0)}
                    </small>
                  )}
                </button>
              ))}
            </div>
            <button
              className="ic-link"
              onClick={() => {
                void board.refetch();
                void selection.refetch();
              }}
            >
              <RefreshCw size={13} /> Refresh
            </button>
          </div>
          {board.isPending ? (
            <div className="ic-dynamic-empty">Loading discovery candidates…</div>
          ) : board.isError ? (
            <div className="ic-dynamic-empty is-error">Opportunity board unavailable.</div>
          ) : visible.length === 0 ? (
            <div className="ic-dynamic-empty">No qualifying shares carry this tag today.</div>
          ) : (
            <div className="ic-stock-grid ic-reference-stock-grid">
              {visible.slice(0, 5).map((card, index) => {
                const move = rankMove(card);
                const control = board.data.evidence.control;
                return (
                  <button
                    key={card.symbol}
                    className={`ic-stock-card ${index % 2 ? "blue" : "mint"} ${selected?.symbol === card.symbol ? "chosen" : ""}`}
                    onClick={() => {
                      setSelectedSymbol(card.symbol);
                    }}
                  >
                    <div className="ic-stock-title">
                      <span className="ic-stock-logo">{card.symbol.slice(0, 1)}</span>
                      <span>
                        <b>{card.symbol}</b>
                        <small title={card.name}>{card.name}</small>
                      </span>
                      <strong>#{card.rank}</strong>
                    </div>
                    <div className="ic-card-price">
                      {card.price ? (
                        <>
                          <b>₹{price.format(card.price.close)}</b>
                          {card.price.changePct != null && (
                            <em className={card.price.changePct >= 0 ? "" : "down"}>
                              {signedPct(card.price.changePct)}
                            </em>
                          )}
                        </>
                      ) : (
                        <em className="ic-index-unavailable">No stored close</em>
                      )}
                    </div>
                    {card.price && <Sparkline values={card.price.spark} label={card.symbol} />}
                    <div className="ic-card-metrics">
                      <span>
                        <small>Discovery score</small>
                        <b>{number(card.score, 1)}</b>
                      </span>
                      <span title={board.data.evidence.study.measure}>
                        <small>Tag hit rate</small>
                        <b>{card.bestTag ? `${number(card.bestTag.hitRatePct, 1)}%` : "—"}</b>
                      </span>
                    </div>
                    <small className="ic-card-evidence">
                      {card.bestTag
                        ? `${card.bestTag.tag} beat NIFTY in ${number(card.bestTag.hitRatePct, 1)}% of past signals (all shares ${number(control.hitRatePct, 1)}%)`
                        : "No measured history for these tags"}
                    </small>
                    <div className="ic-stock-tags">
                      {card.tags.slice(0, 3).map((tag) => (
                        <span key={tag}>{tag}</span>
                      ))}
                    </div>
                    <div className="ic-stock-foot">
                      {move ? <b className={`ic-rank-move ${move.tone}`}>{move.text}</b> : <b>—</b>}
                      <span>
                        Inspect <ArrowUpRight size={12} />
                      </span>
                    </div>
                  </button>
                );
              })}
            </div>
          )}
          <small className="ic-dynamic-footnote">
            {board.data
              ? `Ranked by discovery score on EOD ${board.data.session}${board.data.previousSession ? `, rank change vs ${board.data.previousSession}` : ""} · Hit rate: ${board.data.evidence.study.measure}, ${board.data.evidence.study.period} (${board.data.evidence.study.reference}). Past hit rates are not a forecast.`
              : "Awaiting discovery"}
          </small>
          {board.data && board.data.caveats.length > 0 && (
            <small className="ic-dynamic-footnote">{board.data.caveats.join(" · ")}</small>
          )}
          {selected && (
            <div className="ic-reference-selected">
              <b>{selected.symbol} · Evidence detail</b>
              <span>
                {selected.factors.map((factor) => `${factor.id}: ${factor.evidence}`).join("  ·  ") ||
                  "No factor evidence returned"}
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
              <small>Answers from AuraTrade data only; numbers are checked</small>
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
          {answer && (
            <div className="ic-answer">
              {answer.answer}
              <small className="ic-answer-grounding">
                From {answer.facts.length} AuraTrade facts{answer.session ? ` · EOD ${answer.session}` : ""}
                {answer.model ? ` · ${answer.model}` : ""}
              </small>
              {answer.unverifiedNumbers.length > 0 && (
                <small className="ic-answer-warning">
                  Not in AuraTrade data, do not rely on: {answer.unverifiedNumbers.join(", ")}
                </small>
              )}
            </div>
          )}
          {askError && <div className="ic-answer is-error">{askError}</div>}
          {ask.isPending && <div className="ic-answer">Aura AI is reading the AuraTrade fact sheet…</div>}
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
              Strategy Health <span className="ic-data-pill">GATE</span>
            </h2>
          </div>
          {health.isPending ? (
            <div className="ic-dynamic-empty">Loading strategy health…</div>
          ) : health.isError ? (
            <div className="ic-dynamic-empty is-error">Strategy health unavailable.</div>
          ) : (
            <>
              <div className="ic-health-grid">
                {health.data.strategies.map((s) => {
                  const v = s.validation;
                  const pct = v && v.checksTotal > 0 ? (v.checksPassed / v.checksTotal) * 100 : 0;
                  return (
                    <div className="ic-health-card" key={s.id}>
                      <div
                        className={`ic-health-ring ${v?.passed ? "pass" : ""}`}
                        style={{ "--ring": `${pct.toFixed(0)}%` } as CSSProperties}
                        role="img"
                        aria-label={
                          v
                            ? `${s.name}: ${v.checksPassed} of ${v.checksTotal} gate checks passed`
                            : `${s.name}: not validated`
                        }
                      >
                        <strong>{v ? `${v.checksPassed}/${v.checksTotal}` : "—"}</strong>
                        <small>checks</small>
                      </div>
                      <div className="ic-health-body">
                        <b>{s.name}</b>
                        <span className={`ic-health-verdict ${v ? (v.passed ? "pass" : "fail") : "none"}`}>
                          {v ? (v.passed ? "Gate passed" : "Gate failed") : "No completed gate run"}
                          {" · "}
                          {s.lifecycle ?? "Not approved"}
                        </span>
                        {v ? (
                          <small>
                            Out of sample: {v.oosTrades ?? "—"} trades · win {number(v.oosWinRatePct, 1)}% ·
                            PF {number(v.oosProfitFactor, 2)} · max DD {number(v.maxDrawdownPct, 1)}%
                          </small>
                        ) : (
                          <small>
                            {s.lastAttempt
                              ? `Last run ${s.lastAttempt.status.toLowerCase()}${s.lastAttempt.error ? `: ${s.lastAttempt.error}` : ""}`
                              : "Never submitted"}
                          </small>
                        )}
                        {v && (
                          <small>
                            {v.ref} · run {shortTime(v.finishedAt)}
                          </small>
                        )}
                      </div>
                    </div>
                  );
                })}
              </div>
              {health.data.paper.map((p) => (
                <div className="ic-health-paper" key={p.id}>
                  <span>
                    <b>Paper · {p.name}</b>
                    <small>
                      {p.screen} · since {p.startedOn}
                      {p.session ? ` to ${p.session}` : ""}
                    </small>
                  </span>
                  <span>
                    <small>Return</small>
                    <b className={p.returnPct != null && p.returnPct < 0 ? "down" : "up"}>
                      {p.returnPct != null ? signedPct(p.returnPct) : "—"}
                    </b>
                  </span>
                  <span>
                    <small>NIFTY same period</small>
                    <b>{p.niftyReturnPct != null ? signedPct(p.niftyReturnPct) : "—"}</b>
                  </span>
                  <span>
                    <small>Positions · closed trades</small>
                    <b>
                      {p.positions ?? "—"} · {p.closedTrades}
                    </b>
                  </span>
                </div>
              ))}
              <small className="ic-dynamic-footnote">
                Latest stored gate run per strategy (out-of-sample, after costs). Only approved strategies
                produce signals:{" "}
                {
                  health.data.strategies.filter(
                    (s) => s.lifecycle === "APPROVED" || s.lifecycle === "PAPER_TRADING",
                  ).length
                }{" "}
                of {health.data.strategies.length} approved.
                {health.data.caveats.length > 0 ? ` ${health.data.caveats.join(" · ")}` : ""}
              </small>
            </>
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

      <section className="ic-overview diagnostics">
        <article className="ic-panel ic-engine">
          <div className="ic-panel-head">
            <b>
              OPPORTUNITY ENGINE <CircleHelp size={13} />
            </b>
            <span className="ic-data-pill">BACKEND</span>
          </div>
          {(() => {
            const e = board.data?.engine;
            const share = (part: number | null | undefined, whole: number | null | undefined) =>
              part == null || !whole ? null : (part / whole) * 100;
            return [
              {
                value: e?.scanned,
                label: "Stocks scanned",
                note: e ? `${e.scored} scored` : null,
                pct: e ? 100 : null,
                tone: "mint",
              },
              {
                value: e?.qualified,
                label: "Qualified",
                note: e ? `score ≥ ${e.minScore} and a tag` : null,
                pct: share(e?.qualified, e?.scanned),
                tone: "orange",
              },
              {
                value: e?.newToday,
                label: "New today",
                note: e
                  ? e.newToday == null
                    ? "previous session unknown"
                    : "not qualified yesterday"
                  : null,
                pct: share(e?.newToday, e?.qualified),
                tone: "purple",
              },
              {
                value: e?.tagCounts["momentum-breakout"],
                label: "Breakouts",
                note: e ? "momentum-breakout tag" : null,
                pct: share(e?.tagCounts["momentum-breakout"], e?.qualified),
                tone: "blue",
              },
              {
                value: intraday.data?.length,
                label: "Intraday signals",
                note: intraday.data ? "live candidates" : null,
                pct: intraday.data ? (intraday.data.length > 0 ? 100 : 0) : null,
                tone: "mint",
              },
            ];
          })().map((metric) => (
            <div className="ic-engine-row" key={metric.label}>
              <span className={`ic-icon ${metric.tone}`}>
                <Database size={17} />
              </span>
              <div>
                <b>{metric.value ?? "—"}</b>
                <small>{metric.label}</small>
              </div>
              <div className="ic-progress">
                <small>{metric.note ?? "N/A"}</small>
                <i>
                  <span style={{ width: `${Math.min(100, metric.pct ?? 0).toFixed(1)}%` }} />
                </i>
              </div>
            </div>
          ))}
          <small className="ic-reference-source">
            Discovery: {board.data?.source ?? "not available"} · EOD {board.data?.session ?? "—"} · computed{" "}
            {shortTime(board.data?.computedAt)}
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
