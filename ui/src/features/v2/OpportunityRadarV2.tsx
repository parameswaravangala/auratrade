import { CanonicalRecommendationsPanel } from "./CanonicalRecommendationsPanel";
import { MarketRadar } from "./MarketRadar";
import { SimulationResearchPanel } from "./SimulationResearchPanel";
import { useInstrumentInterest } from "@/features/realtime/realtime-context";
import { RealtimePriceLabel } from "@/features/realtime/RealtimePriceLabel";
import { useLayoutEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { getRouteApi, Link } from "@tanstack/react-router";
import { Activity, ChevronRight, Filter, Radar, RefreshCw, ShieldAlert, Target, Zap } from "lucide-react";
import {
  useMe,
  useCalendarCoverage,
  useDiscovery,
  useFeedMonitorStatus,
  useFreshness,
  useIntradayOpportunities,
  useIntradayOpportunityContext,
  useSelection,
} from "@/api/queries";
import type { DiscoveryView, IntradayOpportunity, OpportunityContextBundle } from "@/api/schemas";
import { useNow } from "@/features/paper/account";
import { istDate, istHm } from "@/lib/time";
import { PaperBuyButton } from "./PaperBuyButton";
import { OmegaLinkPanel } from "./OmegaLinkPanel";
import { LiveNewsPanel } from "./LiveNews";
import { HoldingSuggestionsPanel } from "./HoldingSuggestionsPanel";
import { OmegaNewsPicksPanel } from "./OmegaNewsPicksPanel";
import { ScreenVsRadarPanel } from "./ScreenVsRadarPanel";
import { WatchlistToggle } from "./WatchlistToggle";
import "./opportunity-radar-v2.css";
import { PATTERNS, num, patternLabel, pct } from "./patterns";
import { placeLabels, spreadBubbles, type LabelSide } from "./radar-labels";

const route = getRouteApi("/v2-layout/v2/opportunities");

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
  const owner = useMe().data?.role === "OWNER";
  const selected = route.useSearch().horizon ?? (owner ? "omega" : "swing");
  const horizon = selected === "omega" && !owner ? "swing" : selected;
  const options = [
    ...(owner ? [{ key: "omega" as const, label: "Omega", name: "Omega research" }] : []),
    { key: "swing", label: "Swing", name: "Swing Opportunities" },
    { key: "intraday", label: "Intraday", name: "Intraday Opportunities" },
    { key: "news", label: "News & holdings", name: "News & holdings" },
  ] as const;
  return (
    <div className="or-main radar-workspace">
      <main className="or-content" key={horizon}>
        <div className="radar-title">
          <h1>
            <Radar aria-hidden size={23} /> Opportunity Radar
          </h1>
          <nav aria-label="Radar views">
            {options.map((o) => (
              <Link
                key={o.key}
                to="/v2/opportunities"
                search={{ horizon: o.key }}
                aria-label={o.name}
                aria-current={horizon === o.key ? "page" : undefined}
              >
                {o.label}
              </Link>
            ))}
          </nav>
        </div>
        {horizon === "omega" ? (
          <MarketRadar />
        ) : horizon === "news" ? (
          <div className="or-beside-news">
            <div className="or-beside-news-grid">
              <div>
                <HoldingSuggestionsPanel />
                <OmegaNewsPicksPanel />
              </div>
              <LiveNewsPanel />
            </div>
          </div>
        ) : (
          <>
            <CanonicalRecommendationsPanel key={horizon} style={horizon === "swing" ? "SWING" : "INTRADAY"} />
            <details className="rw-discovery">
              <summary>Explore discovery candidates and raw research signals</summary>
              {horizon === "swing" ? <SwingRadar /> : <IntradayRadar />}
            </details>
          </>
        )}
      </main>
    </div>
  );
}

function SwingRadar() {
  const discovery = useDiscovery(100);
  const freshness = useFreshness();
  const selection = useSelection(10);
  const [pattern, setPattern] = useState<string | null>(null);
  const [minScore, setMinScore] = useState(0);
  const [selectedSymbol, setSelectedSymbol] = useState<string | null>(null);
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
  const selected = selectedSymbol
    ? (candidates.find((candidate) => candidate.symbol === selectedSymbol) ?? null)
    : (visible[0] ?? null);
  useInstrumentInterest(
    [...visible, ...(selected ? [selected] : [])].flatMap((c) =>
      c.instrumentId === undefined ? [] : [c.instrumentId],
    ),
  );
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
    <section aria-label="Swing opportunities">
      <div className="or-horizon-summary">
        <div>
          <h2>Swing opportunities</h2>
          <p>End-of-day research candidates for the next trading session.</p>
        </div>
        <div className="or-data-source" aria-label="Data source">
          {discovery.data ? (
            <>
              {discovery.data.source} · as of <b>{discovery.data.asOf}</b>
              <small>
                {freshness.data?.expectedSession
                  ? discovery.data.asOf >= freshness.data.expectedSession
                    ? "Latest expected EOD session"
                    : "Stale ranking · expected " + freshness.data.expectedSession
                  : "EOD freshness unavailable"}
              </small>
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
            {discovery.data ? num(discovery.data.minScore, 0) : "—"} with at least one latest-session pattern
            rule. Rules are not backtests.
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

      <section className="or-kpis or-swing-kpis" aria-label="Discovery summary">
        <Kpi icon={<Target />} value={discovery.data?.evaluated} label="Shares evaluated" tone="cyan" />
        <Kpi icon={<Filter />} value={discovery.data?.scored} label="Shares scored" tone="green" />
        <Kpi
          icon={<Filter />}
          value={discovery.data?.discovered}
          label={`Qualified (score ≥ ${discovery.data ? num(discovery.data.minScore, 0) : "—"} + tag)`}
          tone="lime"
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
                  void freshness.refetch();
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
                        <RealtimePriceLabel instrumentId={c.instrumentId} />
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

          <div className="or-bottom-panels or-swing-bottom">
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
          <OmegaLinkPanel />
        </section>

        <aside className="or-detail" aria-label="Candidate detail">
          {selected ? (
            <CandidateDetail candidate={selected} />
          ) : (
            <p className="or-tab-content">Select a candidate to see its evidence.</p>
          )}
        </aside>
      </div>
    </section>
  );
}

function CandidateDetail({ candidate: c }: { candidate: Candidate }) {
  return (
    <>
      <div className="or-stock-head">
        <div className="or-stock-logo">{c.symbol.slice(0, 1)}</div>
        <div>
          <h2>{c.symbol}</h2>
          <p>{c.name}</p>
          <RealtimePriceLabel instrumentId={c.instrumentId} />
        </div>
        <span>NSE</span>
      </div>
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

function IntradayRadar() {
  const opportunities = useIntradayOpportunities(undefined, true);
  const feed = useFeedMonitorStatus();
  const calendar = useCalendarCoverage();
  const now = useNow(5_000);
  const today = calendar.data?.today ?? istDate(now);
  const [state, setState] = useState<IntradayOpportunity["state"] | "ACTIVE" | "ALL">("ACTIVE");
  const [symbol, setSymbol] = useState("");
  const [selectedId, setSelectedId] = useState<number | null>(null);
  const specialSession = calendar.data?.years.some((year) =>
    year.specialSessions.some((session) => session.date === today),
  );
  const sessionClosed =
    !specialSession && calendar.data?.todayIsTradingDay === true && calendar.data.lastClosedSession === today;
  const signals = (opportunities.data ?? []).filter((signal) => signal.sessionDate === today);
  const stateFor = (signal: IntradayOpportunity) =>
    sessionClosed && ACTIVE_STATES.has(signal.state) ? "EXPIRED" : signal.state;
  const active = signals.filter((signal) => ACTIVE_STATES.has(stateFor(signal))).length;
  const confirmed = signals.filter((signal) => stateFor(signal) === "CONFIRMED").length;
  const visible = signals.filter((signal) => {
    const effective = stateFor(signal);
    return (
      signal.symbol.includes(symbol.trim().toUpperCase()) &&
      (state === "ALL" || (state === "ACTIVE" ? ACTIVE_STATES.has(effective) : state === effective))
    );
  });
  useInstrumentInterest(visible.map((signal) => signal.instrumentId));
  const selected = visible.find((signal) => signal.id === selectedId) ?? visible[0];
  const context = useIntradayOpportunityContext(selected?.id ?? null);
  const status = feed.isError ? undefined : feed.data;
  const latestTick = status?.feed.lastTickAt;
  const lastCandle = status?.persistence.lastPersistedAt;

  return (
    <section aria-label="Intraday opportunities">
      <SimulationResearchPanel mode="plans" />
      <div className="or-horizon-summary">
        <div>
          <h2>Intraday opportunities</h2>
          <p>
            Current-session research signals from NSE candles.{" "}
            <Link to="/v2/decision-desk">Open paper order approvals</Link>
          </p>
        </div>
        <div className="or-data-source" aria-label="Intraday data source">
          <b>NSE · {today}</b>
          <small>
            {sessionClosed
              ? "Session closed"
              : calendar.data?.todayIsTradingDay === false
                ? "No NSE session today"
                : specialSession
                  ? "Special session · hours unavailable"
                  : calendar.isError || calendar.data?.todayCovered === false
                    ? "Exchange calendar unavailable"
                    : "Current session"}
          </small>
        </div>
      </div>
      <section className="or-kpis or-intraday-kpis" aria-label="Intraday summary">
        <Kpi
          icon={<Zap />}
          value={opportunities.isSuccess ? active : undefined}
          label="Active signals"
          tone="blue"
        />
        <Kpi
          icon={<Activity />}
          value={opportunities.isSuccess ? confirmed : undefined}
          label="Confirmed signals"
          tone="purple"
        />
        <div className="or-regime" aria-label="Intraday feed freshness">
          <div>
            <small>Market feed</small>
            <b>
              {status
                ? status.feed.state.replaceAll("_", " ").toLowerCase()
                : feed.isPending
                  ? "Checking feed"
                  : "Feed status unavailable"}
            </b>
            {latestTick && (
              <small>
                Last tick {istDate(new Date(latestTick))} {istHm(new Date(latestTick))} IST
              </small>
            )}
            {lastCandle && (
              <small>
                Last persisted candle {istDate(new Date(lastCandle))} {istHm(new Date(lastCandle))} IST
              </small>
            )}
            {status?.persistence.blocked && <small>Candle persistence blocked</small>}
          </div>
        </div>
      </section>
      <div className="or-intraday-workspace">
        <Panel title="Session signals">
          <div className="or-intraday-filters">
            <label>
              Stock symbol
              <input
                value={symbol}
                onChange={(event) => {
                  setSymbol(event.target.value);
                }}
              />
            </label>
            <label>
              Signal state
              <select
                value={state}
                onChange={(event) => {
                  setState(event.target.value as typeof state);
                }}
              >
                <option value="ACTIVE">Active</option>
                <option value="ALL">All states</option>
                <option value="DISCOVERED">Discovered</option>
                <option value="QUALIFIED">Qualified</option>
                <option value="CONFIRMED">Confirmed</option>
                <option value="INVALIDATED">Invalidated</option>
                <option value="EXPIRED">Expired</option>
              </select>
            </label>
          </div>
          {opportunities.isPending && <p className="or-panel-note">Loading session signals…</p>}
          {opportunities.isError && (
            <p role="alert" className="or-panel-note">
              Intraday signals unavailable.
            </p>
          )}
          {opportunities.isSuccess && visible.length === 0 && (
            <p className="or-panel-note">
              {signals.length === 0 ? "No intraday signals this session." : "No signals match these filters."}
            </p>
          )}
          {opportunities.isSuccess && (
            <div className="or-signals" aria-label="Intraday signals">
              {visible.map((signal) => (
                <button
                  key={signal.id}
                  type="button"
                  aria-pressed={selected?.id === signal.id}
                  onClick={() => {
                    setSelectedId(signal.id);
                  }}
                >
                  <i className={SIGNAL_TONE[stateFor(signal)]}>
                    <Zap size={14} />
                  </i>
                  <time dateTime={signal.candleTime}>{istHm(new Date(signal.candleTime))}</time>
                  <span>
                    <b>
                      {signal.symbol} · {SIGNAL_LABEL[signal.signalType]}
                    </b>
                    <small>
                      {stateFor(signal)} · score {num(signal.score, 1)}
                    </small>
                    <RealtimePriceLabel instrumentId={signal.instrumentId} />
                  </span>
                  <ChevronRight size={15} />
                </button>
              ))}
            </div>
          )}
          {signals.length >= INTRADAY_LIMIT && (
            <p className="or-panel-note">The latest {INTRADAY_LIMIT} signals are loaded.</p>
          )}
        </Panel>
        <aside className="or-detail" aria-label="Intraday signal detail">
          {selected && opportunities.isSuccess ? (
            <IntradaySignalDetail
              signal={selected}
              sessionExpired={stateFor(selected) !== selected.state}
              context={context.data}
              contextLoading={context.isPending}
              contextError={context.error?.message}
            />
          ) : (
            <p className="or-tab-content">Select a signal to see its evidence.</p>
          )}
        </aside>
      </div>
    </section>
  );
}

function IntradaySignalDetail({
  signal,
  sessionExpired,
  context,
  contextLoading,
  contextError,
}: {
  signal: IntradayOpportunity;
  sessionExpired: boolean;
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
        {sessionExpired && <span>Session expired at market close.</span>}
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
