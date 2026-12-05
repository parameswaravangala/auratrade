import { useLayoutEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { Link } from "@tanstack/react-router";
import { Activity, ChevronRight, Filter, Radar, RefreshCw, ShieldAlert, Target, Zap } from "lucide-react";
import {
  useDiscovery,
  useIntradayOpportunities,
  useIntradayOpportunityContext,
  useSelection,
} from "@/api/queries";
import type { DiscoveryView, IntradayOpportunity, OpportunityContextBundle } from "@/api/schemas";
import { istHm } from "@/lib/time";
import { PaperBuyButton } from "./PaperBuyButton";
import { ScreenVsRadarPanel } from "./ScreenVsRadarPanel";
import { WatchlistToggle } from "./WatchlistToggle";
import "./opportunity-radar-v2.css";
import { PATTERNS, num, patternLabel, pct } from "./patterns";
import { placeLabels, spreadBubbles, type LabelSide } from "./radar-labels";

type Candidate = DiscoveryView["candidates"][number];

const bubbleColor = (c: Candidate) => PATTERNS[c.strategyPatterns[0] ?? ""]?.color ?? "slate";

/** Same palette as .or-sector-legend .c0 to .c7 in opportunity-radar-v2.css. */
const SLICE_COLORS = ["#168ef2", "#00c987", "#ff9c18", "#a73de5", "#6653bd", "#8095c8", "#e94b68", "#b7c9e8"];

const SIGNAL_LABEL: Record<IntradayOpportunity["signalType"], string> = {
  OPENING_RANGE_BREAKOUT: "Opening-range breakout",
  VWAP_RECLAIM: "VWAP reclaim",
  FAILED_BREAKOUT: "Failed breakout",
};
const SIGNAL_TONE: Record<IntradayOpportunity["state"], string> = {
  DISCOVERED: "purple",
  QUALIFIED: "orange",
  CONFIRMED: "green",
  INVALIDATED: "slate",
  EXPIRED: "slate",
};
/** useIntradayOpportunities asks for at most this many signals. */
const INTRADAY_LIMIT = 200;
const ACTIVE_STATES = new Set<IntradayOpportunity["state"]>(["DISCOVERED", "QUALIFIED", "CONFIRMED"]);

const clamp = (v: number, lo: number, hi: number) => Math.min(hi, Math.max(lo, v));

/**
 * Map axes follow the data. Discovery returns its top candidates, which sit in a narrow score band,
 * so fixed 0-100 / ±20% axes piled every bubble into one corner. Bounds snap to 5 score points and
 * 5% relative strength, and bubbles stay inside a plot area clear of the legend and the axes.
 */
type Domain = { lo: number; hi: number };
const PLOT = { left: 9, right: 96, top: 16, bottom: 84 };
/** How many of the highest-scoring candidates the map draws; the list view shows all of them. */
const MAP_SIZES = [25, 50, 100] as const;
type MapSize = (typeof MAP_SIZES)[number];

/** The map's size in pixels, so labels can be placed without overlapping. 0 x 0 until measured. */
function useElementSize<T extends HTMLElement>() {
  const ref = useRef<T>(null);
  const [size, setSize] = useState({ width: 0, height: 0 });
  useLayoutEffect(() => {
    const el = ref.current;
    if (!el || typeof ResizeObserver === "undefined") return;
    const observer = new ResizeObserver(([entry]) => {
      if (entry) setSize({ width: entry.contentRect.width, height: entry.contentRect.height });
    });
    observer.observe(el);
    return () => {
      observer.disconnect();
    };
  }, []);
  return [ref, size] as const;
}

function domain(values: number[], step: number, minSpan: number): Domain {
  if (values.length === 0) return { lo: 0, hi: minSpan };
  let lo = Math.floor(Math.min(...values) / step) * step;
  let hi = Math.ceil(Math.max(...values) / step) * step;
  if (hi - lo < minSpan) {
    const mid = (lo + hi) / 2;
    lo = mid - minSpan / 2;
    hi = mid + minSpan / 2;
  }
  return { lo, hi };
}
const scale = (v: number, d: Domain, from: number, to: number) =>
  from + ((v - d.lo) / (d.hi - d.lo)) * (to - from);
/** Bubble diameter in px grows with volume vs its 20-day average (capped at 3x). */
const mapSize = (c: Candidate) => 16 + clamp(c.volumeRatio20d ?? 1, 0, 3) * 8;
const signedPct = (v: number) => `${v > 0 ? "+" : ""}${Math.round(v * 100)}%`;

export function OpportunityRadar() {
  const discovery = useDiscovery(100);
  const intraday = useIntradayOpportunities();
  const selection = useSelection(10);
  const [pattern, setPattern] = useState<string | null>(null);
  const [minScore, setMinScore] = useState(0);
  const [selectedSymbol, setSelectedSymbol] = useState<string | null>(null);
  const [selectedSignalId, setSelectedSignalId] = useState<number | null>(null);
  const [signalFilter, setSignalFilter] = useState<IntradayOpportunity["state"] | "ALL">("ALL");
  const [view, setView] = useState<"map" | "list">("map");
  const [mapCount, setMapCount] = useState<MapSize>(50);
  const [mapRef, mapPx] = useElementSize<HTMLDivElement>();

  const candidates = useMemo(() => discovery.data?.candidates ?? [], [discovery.data?.candidates]);
  const ruleFor = (id: string) =>
    discovery.data?.patternRules.find((r) => r.id === id)?.rule ?? "Rule not reported by the backend";
  const patternCounts = useMemo(() => {
    const counts = new Map<string, number>();
    for (const c of candidates) for (const p of c.strategyPatterns) counts.set(p, (counts.get(p) ?? 0) + 1);
    return [...counts.entries()].sort((a, b) => b[1] - a[1]);
  }, [candidates]);
  const visible = useMemo(
    () =>
      candidates.filter(
        (c) => c.discoveryScore >= minScore && (pattern == null || c.strategyPatterns.includes(pattern)),
      ),
    [candidates, minScore, pattern],
  );
  const withRs = useMemo(() => visible.filter((c) => c.relativeStrength60d != null), [visible]);
  const plotted = useMemo(
    () => [...withRs].sort((a, b) => b.discoveryScore - a.discoveryScore).slice(0, mapCount),
    [withRs, mapCount],
  );
  const xDomain = useMemo(
    () =>
      domain(
        plotted.map((c) => c.relativeStrength60d ?? 0),
        0.05,
        0.1,
      ),
    [plotted],
  );
  const yDomain = useMemo(
    () =>
      domain(
        plotted.map((c) => c.discoveryScore),
        5,
        10,
      ),
    [plotted],
  );
  // Bubbles start at their data position (pixels) and are nudged apart so none overlap. Until the
  // map is measured they sit at their data position in percent.
  const layout = useMemo(() => {
    const { width, height } = mapPx;
    if (width <= 0 || height <= 0) return null;
    return spreadBubbles(
      plotted.map((c) => ({
        id: c.symbol,
        x: (scale(c.relativeStrength60d ?? 0, xDomain, PLOT.left, PLOT.right) / 100) * width,
        y: (scale(c.discoveryScore, yDomain, PLOT.bottom, PLOT.top) / 100) * height,
        r: mapSize(c) / 2,
      })),
      {
        left: (PLOT.left / 100) * width,
        right: (PLOT.right / 100) * width,
        top: (PLOT.top / 100) * height,
        bottom: (PLOT.bottom / 100) * height,
      },
    );
  }, [plotted, xDomain, yDomain, mapPx]);
  const position = (c: Candidate) => {
    const p = layout?.get(c.symbol);
    return p
      ? { x: (p.x / mapPx.width) * 100, y: (p.y / mapPx.height) * 100 }
      : {
          x: scale(c.relativeStrength60d ?? 0, xDomain, PLOT.left, PLOT.right),
          y: scale(c.discoveryScore, yDomain, PLOT.bottom, PLOT.top),
        };
  };
  const selectedOnMap = selectedSymbol ?? visible[0]?.symbol ?? null;
  // Highest scores first (plotted is sorted); the selected bubble always gets a label.
  const labels = useMemo(
    () =>
      layout
        ? placeLabels(
            plotted.map((c) => ({
              id: c.symbol,
              ...(layout.get(c.symbol) ?? { x: 0, y: 0 }),
              r: mapSize(c) / 2,
              text: c.symbol,
            })),
            mapPx.width,
            mapPx.height,
            new Set(selectedOnMap ? [selectedOnMap] : []),
          )
        : new Map<string, LabelSide>(),
    [plotted, layout, mapPx.width, mapPx.height, selectedOnMap],
  );
  const signals = useMemo(
    () => [...(intraday.data ?? [])].sort((a, b) => b.updatedAt.localeCompare(a.updatedAt)),
    [intraday.data],
  );
  const activeSignals = signals.filter((s) => ACTIVE_STATES.has(s.state));
  const selectedCandidate = candidates.find((c) => c.symbol === selectedSymbol) ?? null;
  const selected = selectedSymbol ? selectedCandidate : (visible[0] ?? null);
  const selectedSignals = selectedSymbol
    ? signals.filter((s) => s.symbol === selectedSymbol)
    : selected
      ? signals.filter((s) => s.symbol === selected.symbol)
      : [];
  const selectedSignal = selectedSignals.find((s) => s.id === selectedSignalId) ?? selectedSignals[0] ?? null;
  const context = useIntradayOpportunityContext(selectedSignal?.id ?? null);
  const visibleSignals = signalFilter === "ALL" ? signals : signals.filter((s) => s.state === signalFilter);
  const regime = selection.data?.regime;
  const skipped = Object.entries(discovery.data?.skipped ?? {}).filter(([, n]) => n > 0);

  const donut = (() => {
    const total = patternCounts.reduce((s, [, n]) => s + n, 0);
    if (total === 0) return "conic-gradient(#1b2d44 0 100%)";
    let at = 0;
    const stops = patternCounts.slice(0, SLICE_COLORS.length).map(([, n], i) => {
      const from = at;
      at += (n / total) * 100;
      return `${SLICE_COLORS[i]} ${from.toFixed(2)}% ${at.toFixed(2)}%`;
    });
    return `conic-gradient(${stops.join(",")}, #1b2d44 ${at.toFixed(2)}% 100%)`;
  })();

  return (
    <div className="or-main">
      <main className="or-content">
        <div className="or-heading">
          <div className="or-heading-icon">
            <Radar size={25} />
          </div>
          <div>
            <h1>Opportunity Radar</h1>
            <p>
              Unvalidated research ranking from end-of-day discovery, plus today&apos;s intraday signals. Not
              trade approvals.
            </p>
          </div>
          <div className="or-data-source" aria-label="Data source">
            {discovery.data ? (
              <>
                {discovery.data.source} · as of <b>{discovery.data.asOf}</b>
              </>
            ) : discovery.isError ? (
              "Discovery unavailable"
            ) : (
              "Loading discovery…"
            )}
          </div>
        </div>

        {discovery.isError && (
          <p role="alert" className="or-tab-content">
            Opportunity discovery failed:{" "}
            {discovery.error instanceof Error ? discovery.error.message : "request failed"}. No candidates are
            shown.
          </p>
        )}

        <section className="or-validation" aria-label="Research status">
          <div className="or-validation-icon" aria-hidden="true">
            <ShieldAlert size={17} />
          </div>
          <div className="or-validation-copy">
            <div className="or-validation-title">
              <b>Research ranking only</b>
              <span>Not a validated strategy or trade approval</span>
            </div>
            <p>
              End-of-day discovery qualifies shares at score ≥{" "}
              {discovery.data ? num(discovery.data.minScore, 0) : "—"} with at least one latest-session
              pattern rule. Rules are not backtests.
            </p>
            {selection.data ? (
              <small>
                Gate-approved selection: {selection.data.approvedStrategies.length} strategies ·{" "}
                {selection.data.passing} shares passing
              </small>
            ) : selection.isError ? (
              <small>Gate-approved selection unavailable.</small>
            ) : null}
          </div>
        </section>

        <section className="or-kpis" aria-label="Discovery summary">
          <Kpi icon={<Target />} value={discovery.data?.evaluated} label="Shares evaluated" tone="cyan" />
          <Kpi icon={<Filter />} value={discovery.data?.scored} label="Shares scored" tone="green" />
          <Kpi
            icon={<Filter />}
            value={discovery.data?.discovered}
            label={`Qualified (score ≥ ${discovery.data ? num(discovery.data.minScore, 0) : "—"} + tag)`}
            tone="lime"
          />
          <Kpi
            icon={<Zap />}
            value={intraday.data ? activeSignals.length : undefined}
            label={
              signals.length >= INTRADAY_LIMIT
                ? `Active intraday signals (latest ${INTRADAY_LIMIT})`
                : "Active intraday signals"
            }
            tone="blue"
          />
          <Kpi
            icon={<Activity />}
            value={intraday.data ? signals.filter((s) => s.state === "CONFIRMED").length : undefined}
            label="Confirmed intraday"
            tone="purple"
          />
          <div className="or-regime" title={regime?.evidence}>
            <span className="or-regime-mark" aria-hidden="true">
              <Activity size={15} />
            </span>
            <div>
              <small>Market regime · NIFTY 50 · EOD</small>
              <b>{regime?.regime ?? (selection.isError ? "UNAVAILABLE" : "…")}</b>
              {regime && <small>Score {num(regime.score, 1)}</small>}
            </div>
          </div>
        </section>

        <div className="or-workspace">
          <aside className="or-filters" aria-label="Filters">
            <div className="or-filter-head">
              <b>Filters</b>
              <button
                type="button"
                onClick={() => {
                  setPattern(null);
                  setMinScore(0);
                }}
              >
                Reset all
              </button>
            </div>
            <FilterGroup title="Pattern tag (not validated)">
              <label className="or-check">
                <input
                  type="radio"
                  name="pattern"
                  checked={pattern == null}
                  onChange={() => {
                    setPattern(null);
                  }}
                />
                All patterns ({candidates.length})
              </label>
              {patternCounts.map(([id, n]) => (
                <label className="or-check" key={id} title={ruleFor(id)}>
                  <input
                    type="radio"
                    name="pattern"
                    checked={pattern === id}
                    onChange={() => {
                      setPattern(id);
                    }}
                  />
                  {patternLabel(id)} ({n})
                </label>
              ))}
            </FilterGroup>
            <div className="or-filter-group">
              <b>Minimum score</b>
              <input
                className="or-range"
                type="range"
                min="0"
                max="100"
                value={minScore}
                aria-label="Minimum discovery score"
                onChange={(e) => {
                  setMinScore(Number(e.target.value));
                }}
              />
              <div className="or-range-label">
                <span>{minScore}</span>
                <span>100</span>
              </div>
            </div>
            <p className="or-filter-note">
              Sector filters need verified sector membership, which is not loaded yet.
            </p>
          </aside>

          <section className="or-center">
            <div className="or-viewbar">
              <div>
                <button
                  type="button"
                  onClick={() => {
                    setView("map");
                  }}
                  className={view === "map" ? "selected" : ""}
                >
                  Opportunity map
                </button>
                <button
                  type="button"
                  onClick={() => {
                    setView("list");
                  }}
                  className={view === "list" ? "selected" : ""}
                >
                  List view
                </button>
              </div>
              <div>
                {view === "map" && (
                  <span className="or-map-count" role="group" aria-label="Bubbles on the map">
                    {MAP_SIZES.map((n) => (
                      <button
                        key={n}
                        type="button"
                        aria-pressed={mapCount === n}
                        className={mapCount === n ? "selected" : ""}
                        onClick={() => {
                          setMapCount(n);
                        }}
                      >
                        Top {n}
                      </button>
                    ))}
                  </span>
                )}
                <button
                  type="button"
                  className="or-square"
                  aria-label="Refresh"
                  onClick={() => {
                    void discovery.refetch();
                    void intraday.refetch();
                  }}
                >
                  <RefreshCw size={14} />
                </button>
              </div>
            </div>

            {view === "map" ? (
              <div className="or-map" role="group" aria-label="Opportunity map" ref={mapRef}>
                <div className="or-map-grid"></div>
                <div className="or-map-vertical">
                  <span>{yDomain.hi}</span>
                  <i></i>
                  <b>Discovery score</b>
                  <i></i>
                  <span>{yDomain.lo}</span>
                </div>
                <div className="or-map-horizontal">
                  <b>{signedPct(xDomain.lo)}</b>
                  <i></i>
                  <span>Relative strength vs NIFTY, 60 sessions</span>
                  <i></i>
                  <b>{signedPct(xDomain.hi)}</b>
                </div>
                <div className="or-legend">
                  <span>
                    <i className="green" />
                    Breakout / 52w high
                  </span>
                  <span>
                    <i className="blue" />
                    Relative strength
                  </span>
                  <span>
                    <i className="orange" />
                    Volume
                  </span>
                  <span>
                    <i className="purple" />
                    Pullback
                  </span>
                  <span>
                    <i className="slate" />
                    Other
                  </span>
                </div>
                {plotted.length > 0 && (
                  <small className="or-map-note">
                    {plotted.length < visible.length &&
                      `Showing the top ${plotted.length} of ${visible.length}; all are in the list view. `}
                    Close bubbles are nudged apart so each can be clicked; exact values are in the panel.
                  </small>
                )}
                {plotted.length === 0 && (
                  <div className="or-map-empty">
                    {discovery.isPending ? "Loading candidates…" : "No candidates match these filters."}
                  </div>
                )}
                {plotted.map((c) => (
                  <button
                    key={c.symbol}
                    type="button"
                    className={
                      "or-bubble " +
                      bubbleColor(c) +
                      (selected?.symbol === c.symbol ? " focused" : "") +
                      (labels.has(c.symbol) ? ` labelled lbl-${labels.get(c.symbol)}` : "")
                    }
                    style={{
                      left: `${position(c).x}%`,
                      top: `${position(c).y}%`,
                      width: mapSize(c),
                      height: mapSize(c),
                    }}
                    onClick={() => {
                      setSelectedSymbol(c.symbol);
                    }}
                    title={`${c.name} · score ${num(c.discoveryScore, 1)}`}
                    aria-label={`${c.symbol}, score ${num(c.discoveryScore, 1)}`}
                  >
                    <span>{c.symbol}</span>
                  </button>
                ))}
              </div>
            ) : (
              <div className="or-list" role="region" aria-label="Candidate list">
                <table>
                  <thead>
                    <tr>
                      <th>Symbol</th>
                      <th>Score</th>
                      <th>20d</th>
                      <th>60d</th>
                      <th>RS 60d</th>
                      <th>Vol ×20d</th>
                      <th>RSI 14</th>
                      <th>Patterns</th>
                    </tr>
                  </thead>
                  <tbody>
                    {visible.map((c) => (
                      <tr key={c.symbol} className={selected?.symbol === c.symbol ? "focused" : ""}>
                        <td>
                          <button
                            type="button"
                            className="or-row-symbol"
                            aria-label={`Show evidence for ${c.symbol}`}
                            onClick={() => {
                              setSelectedSymbol(c.symbol);
                            }}
                          >
                            {c.symbol}
                          </button>
                        </td>
                        <td>{num(c.discoveryScore, 1)}</td>
                        <td>{pct(c.return20d)}</td>
                        <td>{pct(c.return60d)}</td>
                        <td>{pct(c.relativeStrength60d)}</td>
                        <td>{num(c.volumeRatio20d)}</td>
                        <td>{num(c.rsi14, 1)}</td>
                        <td>{c.strategyPatterns.map(patternLabel).join(", ")}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}

            <div className="or-bottom-panels">
              <Panel
                title="Intraday signals"
                aside={
                  intraday.data ? (
                    <span className="or-live-tag">● {activeSignals.length} active</span>
                  ) : undefined
                }
              >
                <div className="or-signal-filters" aria-label="Filter intraday signals by state">
                  {(["ALL", "DISCOVERED", "QUALIFIED", "CONFIRMED", "INVALIDATED", "EXPIRED"] as const).map(
                    (state) => (
                      <button
                        key={state}
                        type="button"
                        aria-pressed={signalFilter === state}
                        onClick={() => {
                          setSignalFilter(state);
                        }}
                      >
                        {state === "ALL" ? "All states" : state.toLowerCase().replaceAll("_", " ")}
                      </button>
                    ),
                  )}
                </div>
                <div className="or-signals" aria-label="Intraday signals">
                  {intraday.isError && <p>Intraday signals unavailable.</p>}
                  {intraday.data && visibleSignals.length === 0 && (
                    <p>
                      {signals.length === 0
                        ? "No intraday signals this session."
                        : "No signals in this state."}
                    </p>
                  )}
                  {visibleSignals.slice(0, 6).map((s) => (
                    <div
                      key={s.id}
                      role="button"
                      tabIndex={0}
                      aria-pressed={selectedSignal?.id === s.id}
                      onClick={() => {
                        setSelectedSymbol(s.symbol);
                        setSelectedSignalId(s.id);
                      }}
                      onKeyDown={(e) => {
                        if (e.key === "Enter" || e.key === " ") {
                          e.preventDefault();
                          setSelectedSymbol(s.symbol);
                          setSelectedSignalId(s.id);
                        }
                      }}
                    >
                      <i className={SIGNAL_TONE[s.state]}>
                        <Zap size={14} />
                      </i>
                      <time dateTime={s.candleTime}>{istHm(new Date(s.candleTime))}</time>
                      <span>
                        <b>
                          {s.symbol} · {SIGNAL_LABEL[s.signalType]}
                        </b>
                        <small>
                          {s.state} · score {num(s.score, 1)}
                        </small>
                      </span>
                      <ChevronRight size={15} />
                    </div>
                  ))}
                </div>
              </Panel>
              <Panel title="Candidates by pattern">
                <div className="or-donut-wrap">
                  <div className="or-donut" style={{ background: donut }}>
                    <div>
                      <b>{discovery.data?.discovered ?? "—"}</b>
                      <small>Candidates</small>
                    </div>
                  </div>
                  <div className="or-sector-legend">
                    {patternCounts.slice(0, SLICE_COLORS.length).map(([id, n], i) => (
                      <div key={id}>
                        <i className={`c${i}`} />
                        <span>{patternLabel(id)}</span>
                        <b>{n}</b>
                      </div>
                    ))}
                  </div>
                </div>
                <small className="or-panel-note">A candidate can match more than one pattern.</small>
              </Panel>
              <Panel title="Skipped in discovery">
                {skipped.length === 0 ? (
                  <p className="or-panel-note">{discovery.data ? "No shares skipped." : "—"}</p>
                ) : (
                  <div className="or-sector-legend">
                    {skipped.map(([reason, n]) => (
                      <div key={reason}>
                        <span>{reason}</span>
                        <b>{n}</b>
                      </div>
                    ))}
                  </div>
                )}
              </Panel>
            </div>
            <ScreenVsRadarPanel />
          </section>

          <aside className="or-detail" aria-label="Candidate detail">
            {selected ? (
              <CandidateDetail
                candidate={selected}
                signals={selectedSignals}
                focusSignal={selectedSignal}
                context={context.data}
                contextLoading={context.isPending}
                contextError={context.error?.message}
              />
            ) : selectedSignal ? (
              <IntradaySignalDetail
                signal={selectedSignal}
                context={context.data}
                contextLoading={context.isPending}
                contextError={context.error?.message}
              />
            ) : (
              <p className="or-tab-content">Select a candidate to see its evidence.</p>
            )}
          </aside>
        </div>
      </main>
    </div>
  );
}

function CandidateDetail({
  candidate: c,
  signals,
  focusSignal,
  context,
  contextLoading,
  contextError,
}: {
  candidate: Candidate;
  signals: IntradayOpportunity[];
  focusSignal: IntradayOpportunity | null;
  context: OpportunityContextBundle | undefined;
  contextLoading: boolean;
  contextError: string | undefined;
}) {
  const latest = focusSignal ?? signals[0];
  return (
    <>
      <div className="or-stock-head">
        <div className="or-stock-logo">{c.symbol.slice(0, 1)}</div>
        <div>
          <h2>{c.symbol}</h2>
          <p>{c.name}</p>
        </div>
        <span>NSE</span>
      </div>
      {latest && (
        <div className="or-price" title="Close of the signal candle, not a live quote">
          <b>₹{latest.close.toFixed(2)}</b>
          <strong>
            {SIGNAL_LABEL[latest.signalType]} · {istHm(new Date(latest.candleTime))} IST
          </strong>
        </div>
      )}
      {latest && selectedSignalContext({ context, contextLoading, contextError })}
      <div className="or-score-card">
        <div>
          <b>{num(c.discoveryScore, 1)}</b>
          <span>Discovery score</span>
          <small>Ranking score · not confidence</small>
        </div>
      </div>
      <div className="or-trigger">
        <b>Patterns</b>
        <div>
          {c.strategyPatterns.length ? (
            c.strategyPatterns.map((p) => <span key={p}>{patternLabel(p)}</span>)
          ) : (
            <span>None</span>
          )}
        </div>
      </div>
      <div className="or-rank">
        <div>
          <small>Return 20d</small>
          <b>{pct(c.return20d)}</b>
          <small>60d {pct(c.return60d)}</small>
        </div>
        <div>
          <small>RS vs NIFTY</small>
          <b>{pct(c.relativeStrength60d)}</b>
          <small>60 sessions</small>
        </div>
        <div>
          <small>Volume</small>
          <b>{num(c.volumeRatio20d)}×</b>
          <small>vs 20-day avg</small>
        </div>
      </div>
      <div className="or-rank">
        <div>
          <small>RSI 14</small>
          <b>{num(c.rsi14, 1)}</b>
        </div>
        <div>
          <small>From 52w high</small>
          <b>{pct(c.distanceFrom52wHigh)}</b>
        </div>
        <div>
          <small>Intraday signals</small>
          <b>{signals.length}</b>
        </div>
      </div>
      <div className="or-why">
        <b>Evidence</b>
        {c.availableFactors.map((f) => (
          <span key={f.id}>
            <i>✓</i>
            {f.evidence}
          </span>
        ))}
        {c.unavailableFactors.length > 0 && (
          <small className="or-panel-note">Not available: {c.unavailableFactors.join(", ")}</small>
        )}
      </div>
      <div className="wl-panel-actions">
        <WatchlistToggle symbol={c.symbol} from="RADAR" /> <PaperBuyButton symbol={c.symbol} />
      </div>
      <Link className="or-analysis" to="/v2/stocks/$symbol" params={{ symbol: c.symbol }}>
        Open stock detail <span>→</span>
      </Link>
    </>
  );
}

function IntradaySignalDetail({
  signal,
  context,
  contextLoading,
  contextError,
}: {
  signal: IntradayOpportunity;
  context: OpportunityContextBundle | undefined;
  contextLoading: boolean;
  contextError: string | undefined;
}) {
  return (
    <>
      <div className="or-stock-head">
        <div className="or-stock-logo">{signal.symbol.slice(0, 1)}</div>
        <div>
          <h2>{signal.symbol}</h2>
          <p>{signal.name}</p>
        </div>
        <span>NSE</span>
      </div>
      <div className="or-price" title="Close of the signal candle, not a live quote">
        <b>₹{signal.close.toFixed(2)}</b>
        <strong>
          {SIGNAL_LABEL[signal.signalType]} · {istHm(new Date(signal.candleTime))} IST
        </strong>
      </div>
      <div className="or-why">
        <b>Intraday evidence</b>
        <span>
          {signal.state.toLowerCase()} · score {num(signal.score, 1)}
        </span>
        <span>{signal.rationale}</span>
      </div>
      {selectedSignalContext({ context, contextLoading, contextError })}
      <Link className="or-analysis" to="/v2/stocks/$symbol" params={{ symbol: signal.symbol }}>
        Open stock detail <span>→</span>
      </Link>
    </>
  );
}

function selectedSignalContext({
  context,
  contextLoading,
  contextError,
}: {
  context: OpportunityContextBundle | undefined;
  contextLoading: boolean;
  contextError: string | undefined;
}) {
  if (contextLoading) return <p className="or-panel-note">Loading signal-time context…</p>;
  if (contextError) return <p className="or-panel-note">Signal-time context unavailable: {contextError}</p>;
  if (!context) return null;

  const groups = [
    ["Sector", context.sector],
    ["Institutional", context.institutional],
    ["Fundamental", context.fundamental],
    ["News & events", context.news],
  ] as const;
  return (
    <section className="or-signal-context" aria-label="Signal-time context">
      <h3>Signal-time context</h3>
      <div className="or-signal-regime">
        <b>Market regime · {context.marketRegime.status}</b>
        <span>
          {context.marketRegime.regime ?? "Unavailable"} · as of {context.marketRegime.asOf}
        </span>
        <small>{context.marketRegime.evidence}</small>
      </div>
      {groups.map(([title, result]) => (
        <details key={title}>
          <summary>
            {title} · {result.availability} · {result.evidence.length} evidence item(s)
          </summary>
          {result.evidence.length === 0 ? (
            <p>{result.unavailableReason ?? "No eligible evidence at signal time."}</p>
          ) : (
            result.evidence.map((item) => (
              <article key={`${item.source}:${item.sourceRecordId}:${item.revision}`}>
                <b>{item.source}</b>
                <span>
                  {item.timestampQuality} · {item.qualityStatus} · revision {item.revision}
                </span>
                <small>
                  Available{" "}
                  {new Date(item.sourceAvailableAt).toLocaleString("en-IN", { timeZone: "Asia/Kolkata" })}
                </small>
                <pre>{prettyPayload(item.payloadJson)}</pre>
              </article>
            ))
          )}
        </details>
      ))}
    </section>
  );
}

function prettyPayload(payload: string) {
  try {
    return JSON.stringify(JSON.parse(payload), null, 2);
  } catch {
    return payload;
  }
}

function Kpi({
  icon,
  value,
  label,
  tone,
}: {
  icon: ReactNode;
  value: number | undefined;
  label: string;
  tone: string;
}) {
  return (
    <div className="or-kpi">
      <i className={tone}>{icon}</i>
      <span>
        <b>{value == null ? "—" : value.toLocaleString("en-IN")}</b>
        <small>{label}</small>
      </span>
    </div>
  );
}

function FilterGroup({ title, children }: { title: string; children: ReactNode }) {
  return (
    <div className="or-filter-group">
      <b>{title}</b>
      <div>{children}</div>
    </div>
  );
}

function Panel({ title, aside, children }: { title: string; aside?: ReactNode; children: ReactNode }) {
  return (
    <section className="or-panel">
      <header>
        <b>{title}</b>
        {aside}
      </header>
      {children}
    </section>
  );
}
