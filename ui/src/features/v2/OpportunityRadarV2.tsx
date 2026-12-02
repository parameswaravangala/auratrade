import { useMemo, useState, type ReactNode } from "react";
import {
  CalendarDays,
  ChevronDown,
  ChevronRight,
  Expand,
  Filter,
  Radar,
  RefreshCw,
  Star,
  Target,
  Zap,
} from "lucide-react";
import "./opportunity-radar-v2.css";
import { V2DataStatus } from "./V2DataStatus";

type Stock = {
  symbol: string;
  name: string;
  x: number;
  y: number;
  size: number;
  color: string;
  score: number;
  confidence: number;
  price: string;
  change: string;
  sector: string;
  volume: string;
  rank: string;
  reason: string[];
};
const stocks: Stock[] = [
  {
    symbol: "RELIANCE",
    name: "Reliance Industries Ltd.",
    x: 57,
    y: 22,
    size: 44,
    color: "green",
    score: 92,
    confidence: 91,
    price: "2,392.50",
    change: "+42.80 (+1.82%)",
    sector: "Energy",
    volume: "+216%",
    rank: "#1",
    reason: [
      "Strong breakout with volume expansion",
      "Relative strength in top decile",
      "Sector leadership improving",
      "Aligned with current market regime",
    ],
  },
  {
    symbol: "HDFCBANK",
    name: "HDFC Bank Ltd.",
    x: 24,
    y: 29,
    size: 31,
    color: "blue",
    score: 88,
    confidence: 87,
    price: "1,742.80",
    change: "+18.40 (+1.07%)",
    sector: "Banking",
    volume: "+142%",
    rank: "#2",
    reason: [
      "Relative strength improving",
      "Price above key moving averages",
      "Institutional accumulation trend",
    ],
  },
  {
    symbol: "LT",
    name: "Larsen & Toubro Ltd.",
    x: 41,
    y: 32,
    size: 28,
    color: "green",
    score: 86,
    confidence: 84,
    price: "3,684.20",
    change: "+51.60 (+1.42%)",
    sector: "Capital Goods",
    volume: "+128%",
    rank: "#3",
    reason: ["Fresh momentum breakout", "Capital goods sector leadership", "Above 20 and 50 day averages"],
  },
  {
    symbol: "ICICIBANK",
    name: "ICICI Bank Ltd.",
    x: 14,
    y: 41,
    size: 27,
    color: "blue",
    score: 84,
    confidence: 82,
    price: "1,298.40",
    change: "+12.70 (+0.99%)",
    sector: "Banking",
    volume: "+118%",
    rank: "#4",
    reason: ["Strong relative strength", "Volume expansion confirmed", "Banking breadth positive"],
  },
  {
    symbol: "TCS",
    name: "Tata Consultancy Services",
    x: 31,
    y: 50,
    size: 25,
    color: "purple",
    score: 78,
    confidence: 76,
    price: "3,842.00",
    change: "+21.50 (+0.56%)",
    sector: "IT",
    volume: "+84%",
    rank: "#8",
    reason: ["Trend structure improving", "Momentum recovering", "IT sector stabilising"],
  },
  {
    symbol: "BHARTIARTL",
    name: "Bharti Airtel Ltd.",
    x: 65,
    y: 39,
    size: 20,
    color: "purple",
    score: 81,
    confidence: 80,
    price: "1,894.70",
    change: "+26.30 (+1.41%)",
    sector: "Telecom",
    volume: "+96%",
    rank: "#6",
    reason: ["Relative strength in top quartile", "Consistent higher highs", "Positive sector breadth"],
  },
  {
    symbol: "TATAMOTORS",
    name: "Tata Motors Ltd.",
    x: 75,
    y: 46,
    size: 21,
    color: "orange",
    score: 77,
    confidence: 74,
    price: "782.65",
    change: "+9.25 (+1.20%)",
    sector: "Automobiles",
    volume: "+105%",
    rank: "#9",
    reason: ["Breakout attempt underway", "Volume above 20-day average", "Watch closing confirmation"],
  },
  {
    symbol: "INFY",
    name: "Infosys Ltd.",
    x: 94,
    y: 40,
    size: 23,
    color: "slate",
    score: 73,
    confidence: 71,
    price: "1,612.30",
    change: "+8.20 (+0.51%)",
    sector: "IT",
    volume: "+62%",
    rank: "#14",
    reason: ["Base formation", "Momentum stabilising", "Awaiting stronger volume"],
  },
  {
    symbol: "TATAPOWER",
    name: "Tata Power Company Ltd.",
    x: 88,
    y: 55,
    size: 25,
    color: "green",
    score: 83,
    confidence: 81,
    price: "418.75",
    change: "+7.60 (+1.85%)",
    sector: "Energy",
    volume: "+174%",
    rank: "#5",
    reason: ["Breakout with volume expansion", "Sector momentum positive", "Relative strength improving"],
  },
  {
    symbol: "SUNPHARMA",
    name: "Sun Pharmaceutical Industries",
    x: 8,
    y: 68,
    size: 24,
    color: "orange",
    score: 76,
    confidence: 72,
    price: "1,742.60",
    change: "+14.20 (+0.82%)",
    sector: "Pharma",
    volume: "+89%",
    rank: "#10",
    reason: ["Defensive sector strength", "Trend remains constructive", "Momentum above baseline"],
  },
  {
    symbol: "SBIN",
    name: "State Bank of India",
    x: 57,
    y: 60,
    size: 17,
    color: "blue",
    score: 79,
    confidence: 78,
    price: "812.30",
    change: "+8.75 (+1.09%)",
    sector: "Banking",
    volume: "+131%",
    rank: "#7",
    reason: ["Banking sector momentum", "Relative strength rising", "Volume confirms participation"],
  },
  {
    symbol: "JSWSTEEL",
    name: "JSW Steel Ltd.",
    x: 75,
    y: 65,
    size: 20,
    color: "purple",
    score: 72,
    confidence: 69,
    price: "1,012.50",
    change: "+6.10 (+0.61%)",
    sector: "Metals",
    volume: "+73%",
    rank: "#16",
    reason: ["Early trend reversal", "Metal sector breadth mixed", "Needs follow-through"],
  },
  {
    symbol: "ADANIPORTS",
    name: "Adani Ports & SEZ Ltd.",
    x: 96,
    y: 64,
    size: 20,
    color: "purple",
    score: 70,
    confidence: 67,
    price: "1,438.00",
    change: "+11.40 (+0.80%)",
    sector: "Industrials",
    volume: "+66%",
    rank: "#18",
    reason: ["Momentum positive", "Resistance nearby", "Risk/reward moderate"],
  },
  {
    symbol: "POWERGRID",
    name: "Power Grid Corporation",
    x: 86,
    y: 75,
    size: 19,
    color: "blue",
    score: 69,
    confidence: 68,
    price: "328.20",
    change: "+2.60 (+0.80%)",
    sector: "Utilities",
    volume: "+58%",
    rank: "#20",
    reason: ["Stable relative strength", "Low volatility trend", "Breakout not yet confirmed"],
  },
  {
    symbol: "WIPRO",
    name: "Wipro Ltd.",
    x: 44,
    y: 84,
    size: 16,
    color: "orange",
    score: 61,
    confidence: 58,
    price: "284.70",
    change: "-1.25 (-0.44%)",
    sector: "IT",
    volume: "+42%",
    rank: "#31",
    reason: ["Momentum below threshold", "Weak sector participation", "Wait for trend confirmation"],
  },
  {
    symbol: "COALINDIA",
    name: "Coal India Ltd.",
    x: 72,
    y: 81,
    size: 18,
    color: "slate",
    score: 65,
    confidence: 62,
    price: "428.60",
    change: "+1.80 (+0.42%)",
    sector: "Energy",
    volume: "+39%",
    rank: "#26",
    reason: ["Consolidating near support", "Volume remains muted", "No fresh trigger"],
  },
  {
    symbol: "ONGC",
    name: "Oil & Natural Gas Corporation",
    x: 96,
    y: 84,
    size: 16,
    color: "orange",
    score: 63,
    confidence: 60,
    price: "247.85",
    change: "+0.65 (+0.26%)",
    sector: "Energy",
    volume: "+34%",
    rank: "#29",
    reason: ["Range-bound structure", "Energy peers stronger", "No breakout confirmation"],
  },
  {
    symbol: "ITC",
    name: "ITC Ltd.",
    x: 44,
    y: 56,
    size: 18,
    color: "slate",
    score: 68,
    confidence: 65,
    price: "462.80",
    change: "+2.10 (+0.46%)",
    sector: "FMCG",
    volume: "+51%",
    rank: "#22",
    reason: ["Stable trend structure", "Relative strength neutral", "Awaiting catalyst"],
  },
  {
    symbol: "ASIANPAINT",
    name: "Asian Paints Ltd.",
    x: 56,
    y: 49,
    size: 12,
    color: "orange",
    score: 67,
    confidence: 64,
    price: "2,418.00",
    change: "+17.50 (+0.73%)",
    sector: "Consumer",
    volume: "+48%",
    rank: "#24",
    reason: ["Early recovery signal", "Consumer sector mixed", "Needs stronger confirmation"],
  },
  {
    symbol: "HINDUNILVR",
    name: "Hindustan Unilever Ltd.",
    x: 19,
    y: 82,
    size: 16,
    color: "slate",
    score: 62,
    confidence: 59,
    price: "2,412.60",
    change: "-4.20 (-0.17%)",
    sector: "FMCG",
    volume: "+32%",
    rank: "#30",
    reason: ["Defensive profile", "Momentum subdued", "No active breakout"],
  },
  {
    symbol: "ULTRACEMCO",
    name: "UltraTech Cement Ltd.",
    x: 39,
    y: 69,
    size: 13,
    color: "green",
    score: 74,
    confidence: 71,
    price: "11,240.00",
    change: "+86.00 (+0.77%)",
    sector: "Cement",
    volume: "+91%",
    rank: "#12",
    reason: ["Trend continuation", "Sector strength improving", "Volume confirmation developing"],
  },
  {
    symbol: "DRREDDY",
    name: "Dr. Reddy's Laboratories",
    x: 23,
    y: 72,
    size: 14,
    color: "purple",
    score: 66,
    confidence: 63,
    price: "1,284.30",
    change: "+3.40 (+0.27%)",
    sector: "Pharma",
    volume: "+41%",
    rank: "#25",
    reason: ["Consolidation phase", "Pharma breadth positive", "No fresh trigger"],
  },
];
const sectors = [
  ["Banking", 12, 28],
  ["Capital Goods", 8, 19],
  ["Energy", 6, 14],
  ["Pharma", 6, 14],
  ["IT", 5, 12],
  ["Automobiles", 4, 10],
  ["FMCG", 3, 7],
  ["Others", 2, 5],
] as const;
const signals = [
  ["10:01", "RELIANCE entered Top 3", "Breakout signal with strong volume", "green"],
  ["09:47", "Banking sector became strongest", "Sector momentum score increased to 92", "orange"],
  ["09:31", "6 new breakout opportunities", "Across Banking, Capital Goods, Energy", "purple"],
  ["09:12", "TATAPOWER moved to High Conviction", "Breakout + Relative Strength alignment", "green"],
] as const;
const sectorsFilter = [
  "Banking",
  "Capital Goods",
  "Energy",
  "IT",
  "Pharma",
  "Automobiles",
  "FMCG",
  "Metals",
  "Realty",
  "Others",
];
const strategies = [
  "Momentum Breakout",
  "EMA Pullback",
  "Relative Strength",
  "52 Week High",
  "Earnings Momentum",
  "Volume Surge",
  "Mean Reversion",
];

export function OpportunityRadar() {
  const [selected, setSelected] = useState("RELIANCE");
  const [regime, setRegime] = useState("All");
  const [sector, setSector] = useState("All Sectors");
  const [strategy, setStrategy] = useState("All Strategies");
  const [score, setScore] = useState(0);
  const [view, setView] = useState("Opportunity Map");
  const [tab, setTab] = useState("Overview");
  const [range, setRange] = useState("Last 7 Days");
  const stock = stocks.find((s) => s.symbol === selected) ?? stocks[0];
  if (!stock) return null;
  const visible = useMemo(
    () => stocks.filter((s) => (sector === "All Sectors" || s.sector === sector) && s.score >= score),
    [sector, score],
  );
  return (
    <div className="or-main">
      <main className="or-content">
        \n <V2DataStatus />
        <div className="or-heading">
          <div className="or-heading-icon">
            <Radar size={25} />
          </div>
          <div>
            <h1>Opportunity Radar</h1>
            <p>
              Explore high-conviction opportunities across the market using AI-powered multi-strategy
              intelligence.
            </p>
          </div>
          <div className="or-data-source">
            Live Market Data via <b>upstox</b>
          </div>
          <blockquote>“See the entire opportunity landscape. Not just a watchlist.”</blockquote>
        </div>
        <section className="or-kpis">
          <Kpi icon={<Target />} value="500" label="Stocks Scanned" tone="cyan" />
          <Kpi icon={<Filter />} value="42" label="Qualified Opportunities" tone="green" />
          <Kpi icon={<Star />} value="18" label="High Conviction" tone="lime" />
          <Kpi icon={<Zap />} value="6" label="New Breakouts" tone="blue" />
          <Kpi icon={<CalendarDays />} value="4" label="Earnings Catalysts" tone="purple" />
          <div className="or-regime">
            <span className="or-live-dot"></span>
            <div>
              <small>Market Regime:</small>
              <b>BULLISH</b>
              <small>Confidence 87%</small>
            </div>
            <div className="or-progress">
              <i />
            </div>
          </div>
        </section>
        <div className="or-workspace">
          <aside className="or-filters">
            <div className="or-filter-head">
              <b>Filters</b>
              <button
                onClick={() => {
                  setRegime("All");
                  setSector("All Sectors");
                  setStrategy("All Strategies");
                  setScore(0);
                }}
              >
                Reset All
              </button>
            </div>
            <FilterGroup title="Market Regime">
              {["All", "Bullish", "Sideways", "Bearish"].map((x) => (
                <button
                  key={x}
                  className={regime === x ? "chosen" : ""}
                  onClick={() => {
                    setRegime(x);
                  }}
                >
                  {x}
                </button>
              ))}
            </FilterGroup>
            <FilterGroup title="Sectors">
              <label className="or-check">
                <input
                  type="checkbox"
                  checked={sector === "All Sectors"}
                  onChange={() => {
                    setSector("All Sectors");
                  }}
                />{" "}
                All Sectors
              </label>
              {sectorsFilter.map((s, i) => (
                <label className="or-check" key={s}>
                  <input
                    type="checkbox"
                    checked={sector === s}
                    onChange={() => {
                      setSector(sector === s ? "All Sectors" : s);
                    }}
                  />
                  {s} ({[12, 8, 6, 5, 6, 7, 4, 5, 3, 10][i]})
                </label>
              ))}
            </FilterGroup>
            <FilterGroup title="Strategy Signals">
              <label className="or-check">
                <input
                  type="checkbox"
                  checked={strategy === "All Strategies"}
                  onChange={() => {
                    setStrategy("All Strategies");
                  }}
                />{" "}
                All Strategies
              </label>
              {strategies.map((s) => (
                <label className="or-check" key={s}>
                  <input
                    type="checkbox"
                    checked={strategy === s}
                    onChange={() => {
                      setStrategy(s);
                    }}
                  />
                  {s}
                </label>
              ))}
            </FilterGroup>
            <div className="or-filter-group">
              <b>Score Range</b>
              <input
                className="or-range"
                type="range"
                min="0"
                max="100"
                value={score}
                onChange={(e) => {
                  setScore(Number(e.target.value));
                }}
              />
              <div className="or-range-label">
                <span>{score}</span>
                <span>100</span>
              </div>
            </div>
            <button
              className="or-apply"
              onClick={() => {
                setSelected(visible[0]?.symbol ?? "RELIANCE");
              }}
            >
              Apply Filters
            </button>
          </aside>
          <section className="or-center">
            <div className="or-viewbar">
              <div>
                {["Opportunity Map", "Sector View", "Strategy View", "Heatmap View", "List View"].map((v) => (
                  <button
                    key={v}
                    onClick={() => {
                      setView(v);
                    }}
                    className={view === v ? "selected" : ""}
                  >
                    {v}
                  </button>
                ))}
              </div>
              <div>
                <button className="or-select">
                  Combined Score <ChevronDown size={13} />
                </button>
                <button className="or-square">
                  <RefreshCw size={14} />
                </button>
                <button className="or-square">
                  <Expand size={14} />
                </button>
              </div>
            </div>
            <div className="or-map">
              <div className="or-map-grid"></div>
              <div className="or-map-vertical">
                <span>Higher</span>
                <i></i>
                <b>Expected Return</b>
                <i></i>
                <span>Lower</span>
              </div>
              <div className="or-map-horizontal">
                <b>LOW RISK</b>
                <i></i>
                <span>Risk</span>
                <i></i>
                <b>HIGH RISK</b>
              </div>
              <div className="or-map-label top">HIGH CONFIDENCE</div>
              <div className="or-map-label bottom">LOW CONFIDENCE</div>
              <div className="or-legend">
                <span>
                  <i className="green" />
                  Breakout
                </span>
                <span>
                  <i className="blue" />
                  Relative Strength
                </span>
                <span>
                  <i className="orange" />
                  Earnings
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
              {visible.map((s) => (
                <button
                  key={s.symbol}
                  className={"or-bubble " + s.color + (selected === s.symbol ? " focused" : "")}
                  style={{ left: `${s.x}%`, top: `${s.y}%`, width: s.size, height: s.size }}
                  onClick={() => {
                    setSelected(s.symbol);
                    setTab("Overview");
                  }}
                  title={s.name}
                >
                  <span>{s.symbol}</span>
                </button>
              ))}
              <div className="or-map-tooltip" style={{ left: `${stock.x}%`, top: `${stock.y}%` }}>
                <b>{stock.symbol}</b>
                <span>Score: {stock.score}</span>
                <span>Confidence: {stock.confidence}%</span>
                <ChevronRight size={16} />
              </div>
            </div>
            <div className="or-bottom-panels">
              <Panel
                title="Recent Opportunity Signals"
                aside={<span className="or-live-tag">● Live</span>}
                action="View All →"
              >
                <div className="or-signals">
                  {signals.map(([t, h, d, c]) => (
                    <div key={t}>
                      <i className={c}>
                        <Zap size={14} />
                      </i>
                      <time>{t}</time>
                      <span>
                        <b>{h}</b>
                        <small>{d}</small>
                      </span>
                      <ChevronRight size={15} />
                    </div>
                  ))}
                </div>
              </Panel>
              <Panel title="Sector Opportunity Distribution">
                <div className="or-donut-wrap">
                  <div className="or-donut">
                    <div>
                      <b>42</b>
                      <small>
                        Qualified
                        <br />
                        Opportunities
                      </small>
                    </div>
                  </div>
                  <div className="or-sector-legend">
                    {sectors.map(([n, v, p], i) => (
                      <div key={n}>
                        <i className={`c${i}`} />
                        <span>{n}</span>
                        <b>
                          {v} ({p}%)
                        </b>
                      </div>
                    ))}
                  </div>
                </div>
              </Panel>
              <Panel title="Opportunity Trends">
                <div className="or-trend-head">
                  <span></span>
                  <select
                    value={range}
                    onChange={(e) => {
                      setRange(e.target.value);
                    }}
                  >
                    <option>Last 7 Days</option>
                    <option>Last 30 Days</option>
                  </select>
                </div>
                <TrendChart />
              </Panel>
            </div>
          </section>
          <aside className="or-detail">
            <div className="or-stock-head">
              <div className="or-stock-logo">{stock.symbol.slice(0, 1)}</div>
              <div>
                <h2>{stock.symbol}</h2>
                <p>{stock.name}</p>
              </div>
              <span>NSE</span>
            </div>
            <div className="or-price">
              <b>₹{stock.price}</b>
              <strong>{stock.change}</strong>
            </div>
            <div className="or-tags">
              <span>{stock.sector}</span>
              <span>Large Cap</span>
            </div>
            <div className="or-tabs">
              {["Overview", "Strategy Signals", "Key Metrics", "News"].map((t) => (
                <button
                  key={t}
                  onClick={() => {
                    setTab(t);
                  }}
                  className={tab === t ? "active" : ""}
                >
                  {t}
                </button>
              ))}
            </div>
            {tab === "Overview" ? (
              <>
                <div className="or-score-card">
                  <div>
                    <b>{stock.score}</b>
                    <span>Combined Score</span>
                    <small>(out of 100)</small>
                  </div>
                  <div
                    className="or-confidence"
                    style={{
                      background: `conic-gradient(#10d9c3 ${stock.confidence * 3.6}deg,#123044 0deg)`,
                    }}
                  >
                    <div>
                      <b>{stock.confidence}%</b>
                      <small>Confidence</small>
                    </div>
                  </div>
                </div>
                <div className="or-trigger">
                  <b>Triggered by</b>
                  <div>
                    <span>Momentum Breakout</span>
                    <span>Relative Strength</span>
                    <span>52 Week High</span>
                  </div>
                </div>
                <div className="or-rank">
                  <div>
                    <small>Rank</small>
                    <b>{stock.rank}</b>
                    <strong>↑ +6</strong>
                    <small>(vs. #7 yesterday)</small>
                  </div>
                  <div>
                    <small>Volume Change</small>
                    <b className="green-text">{stock.volume}</b>
                    <small>vs 20-day avg</small>
                  </div>
                  <div>
                    <small>Sector</small>
                    <b>{stock.sector}</b>
                    <small>Sector Rank: #1</small>
                  </div>
                </div>
                <div className="or-why">
                  <b>Why This Opportunity?</b>
                  {stock.reason.map((r) => (
                    <span key={r}>
                      <i>✓</i>
                      {r}
                    </span>
                  ))}
                </div>
              </>
            ) : (
              <div className="or-tab-content">
                <b>{tab}</b>
                <p>
                  Evidence and supporting indicators for {stock.symbol} will be presented here with source
                  timestamps and confidence.
                </p>
              </div>
            )}
            <button
              className="or-analysis"
              onClick={() => {
                setTab("Key Metrics");
              }}
            >
              View Full Analysis <span>→</span>
            </button>
          </aside>
        </div>
        <footer className="or-footer">More opportunities. Smarter selection. Higher conviction.</footer>
      </main>
    </div>
  );
}
function Kpi({ icon, value, label, tone }: { icon: ReactNode; value: string; label: string; tone: string }) {
  return (
    <div className="or-kpi">
      <i className={tone}>{icon}</i>
      <span>
        <b>{value}</b>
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
function Panel({
  title,
  aside,
  action,
  children,
}: {
  title: string;
  aside?: ReactNode;
  action?: string;
  children: ReactNode;
}) {
  return (
    <section className="or-panel">
      <header>
        <b>{title}</b>
        {aside}
        {action && <button>{action}</button>}
      </header>
      {children}
    </section>
  );
}
function TrendChart() {
  return (
    <svg
      className="or-trend-chart"
      viewBox="0 0 400 150"
      role="img"
      aria-label="Opportunity count trend over seven days"
    >
      <g className="grid-lines">
        <path d="M35 15H390M35 55H390M35 95H390M35 130H390" />
      </g>
      <g className="axis-labels">
        <text x="4" y="18">
          60
        </text>
        <text x="4" y="58">
          40
        </text>
        <text x="4" y="98">
          20
        </text>
        <text x="10" y="133">
          0
        </text>
      </g>
      <path
        className="trend-bars"
        d="M52 85V130H75V85ZM105 99V130H128V99ZM158 79V130H181V79ZM211 86V130H234V86ZM264 82V130H287V82ZM317 72V130H340V72ZM370 58V130H393V58Z"
      />
      <path className="trend-line" d="M52 91L116 88L169 83L222 78L275 70L328 65L381 51" />
      <g className="trend-dots">
        <circle cx="52" cy="91" r="3" />
        <circle cx="116" cy="88" r="3" />
        <circle cx="169" cy="83" r="3" />
        <circle cx="222" cy="78" r="3" />
        <circle cx="275" cy="70" r="3" />
        <circle cx="328" cy="65" r="3" />
        <circle cx="381" cy="51" r="3" />
      </g>
      <g className="x-labels">
        <text x="44" y="145">
          Nov 19
        </text>
        <text x="98" y="145">
          Nov 20
        </text>
        <text x="151" y="145">
          Nov 21
        </text>
        <text x="204" y="145">
          Nov 22
        </text>
        <text x="257" y="145">
          Nov 23
        </text>
        <text x="310" y="145">
          Nov 24
        </text>
        <text x="363" y="145">
          Nov 25
        </text>
      </g>
    </svg>
  );
}
