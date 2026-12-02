import { useMemo, useState, type ReactNode } from "react";
import { Link } from "@tanstack/react-router";
import {
  Activity, ArrowRight, Bell, Bot, BrainCircuit, CandlestickChart, CheckCircle2,
  ChevronRight, CircleHelp, Command, Compass, Gauge, Layers3,
  Lightbulb, LockKeyhole, MessageCircle, Moon, Search, Send, ShieldCheck,
  SlidersHorizontal, Sparkles, Sun, TrendingUp, Wallet, X, CircleDollarSign, UsersRound, Rocket, ChartNoAxesCombined, CalendarDays
} from "lucide-react";
import "./intelligence-center-v2.css";
import { V2DataStatus } from "./V2DataStatus";

type Opportunity = { symbol: string; name: string; price: string; change: string; score: number; confidence: number; tags: string[]; rank: string; line: string; tone: string; delta: string };
const opportunities: Opportunity[] = [
  { symbol: "RELIANCE", name: "Reliance Industries", price: "₹2,392.50", change: "+1.82%", score: 92, confidence: 91, tags: ["Breakout", "Relative Strength", "52W High"], rank: "#1", line: "2,7 12,8 22,5 32,7 42,3 52,4 62,1 72,3 82,-1 92,0 102,-5 112,-4 122,-8 132,-7 142,-12 152,-14", tone: "mint", delta: "+6 ranks today" },
  { symbol: "HDFCBANK", name: "HDFC Bank", price: "₹1,632.10", change: "+0.98%", score: 89, confidence: 88, tags: ["Relative Strength", "Pullback"], rank: "#2", line: "2,9 12,7 22,8 32,4 42,6 52,2 62,3 72,-2 82,0 92,-4 102,-6 112,-4 122,-9 132,-11 142,-10 152,-15", tone: "blue", delta: "+3 ranks today" },
  { symbol: "LT", name: "Larsen & Toubro", price: "₹3,632.10", change: "+1.68%", score: 87, confidence: 84, tags: ["Breakout", "Sector Leader"], rank: "#3", line: "2,10 12,8 22,9 32,5 42,6 52,3 62,4 72,-1 82,-3 92,-1 102,-5 112,-7 122,-6 132,-12 142,-13 152,-16", tone: "mint", delta: "+5 ranks today" },
  { symbol: "ICICIBANK", name: "ICICI Bank", price: "₹1,245.15", change: "+0.76%", score: 85, confidence: 82, tags: ["Momentum", "Earnings Play"], rank: "#4", line: "2,9 12,10 22,6 32,8 42,5 52,3 62,6 72,0 82,2 92,-4 102,-3 112,-7 122,-6 132,-10 142,-12 152,-14", tone: "purple", delta: "+4 ranks today" },
  { symbol: "TATAMOTORS", name: "Tata Motors", price: "₹987.25", change: "+2.14%", score: 83, confidence: 80, tags: ["Breakout", "High Volume"], rank: "#4", line: "2,10 12,7 22,8 32,3 42,5 52,1 62,3 72,-3 82,-1 92,-4 102,-8 112,-7 122,-10 132,-12 142,-15 152,-18", tone: "blue", delta: "+7 ranks today" }
];
const strategies = [
  { name: "Momentum Breakout", target: "2R – 3R", score: 95, signals: 42, return: "+18.6%", tone: "mint" },
  { name: "EMA Pullback", target: "1.5R – 2R", score: 81, signals: 28, return: "+11.4%", tone: "amber" },
  { name: "Relative Strength", target: "2R – 3R", score: 92, signals: 36, return: "+14.2%", tone: "mint" },
  { name: "52W High Momentum", target: "2R – 3R", score: 78, signals: 19, return: "+9.8%", tone: "amber" },
  { name: "Earnings Momentum", target: "1R – 2R", score: 74, signals: 12, return: "+8.1%", tone: "red" }
];
const sectors = [{name:"Banking",v:"+2.4%",w:82},{name:"Capital Goods",v:"+1.8%",w:65},{name:"Energy",v:"+1.2%",w:44},{name:"Pharma",v:"+0.9%",w:38},{name:"Automobiles",v:"+0.7%",w:28},{name:"IT",v:"-0.3%",w:14},{name:"FMCG",v:"-0.4%",w:12},{name:"Realty",v:"-0.5%",w:10}];
const prompts = ["Why is Reliance ranked #1?","Show strongest sectors today","What changed in the market?","Compare strategy performance","Find almost-qualified stocks","Summarize today’s earnings"];
const engineMetrics = [
  { n: "500", t: "Stocks Scanned", p: "100%", c: "mint", icon: <CircleDollarSign size={18} /> },
  { n: "42", t: "Qualified Opportunities", p: "8.4%", c: "orange", icon: <UsersRound size={18} /> },
  { n: "18", t: "High Conviction", p: "3.6%", c: "purple", icon: <Rocket size={18} /> },
  { n: "6", t: "New Breakouts", p: "1.2%", c: "mint", icon: <ChartNoAxesCombined size={18} /> },
  { n: "4", t: "Earnings Catalysts", p: "0.8%", c: "blue", icon: <CalendarDays size={18} /> },
];

function Sparkline({ tone = "mint", line = "0,12 12,10 24,11 36,5 48,8 60,3 72,5 84,0 96,2 108,-4 120,-6 132,-8 144,-11 156,-14" }: { tone?: string; line?: string }) {
  const color = tone === "purple" ? "#a78bfa" : tone === "blue" ? "#20a7ff" : "#00e4b0";
  const points = line.split(" ").map((p) => { const [x,y] = p.split(",").map(Number); return x + "," + (22 + (y ?? 0)); }).join(" ");
  return <svg className="ic-spark" viewBox="0 0 160 34" preserveAspectRatio="none" aria-hidden="true"><defs><linearGradient id={"fill-" + tone} x1="0" x2="0" y1="0" y2="1"><stop offset="0" stopColor={color} stopOpacity=".28"/><stop offset="1" stopColor={color} stopOpacity="0"/></linearGradient></defs><polygon points={"0,34 " + points + " 160,34"} fill={"url(#fill-" + tone + ")"} /><polyline points={points} fill="none" stroke={color} strokeWidth="1.7" vectorEffect="non-scaling-stroke" /></svg>;
}
function Ring({ value, tone = "mint", small = false, label }: { value:number; tone?:string; small?:boolean; label?:string }) {
  const color = tone === "amber" ? "#f5a623" : tone === "red" ? "#ff526b" : "#00dfae";
  return <div className={"ic-ring" + (small ? " small" : "")} style={{background:"conic-gradient(" + color + " " + value + "%, #263953 " + value + "% 100%)"}}><div><strong>{value}%</strong>{label && <span>{label}</span>}</div></div>;
}
function IconTile({children, tone="mint"}:{children:ReactNode;tone?:string}) { return <span className={"ic-icon " + tone}>{children}</span>; }

function BearArtwork() {
  return <svg className="ic-bear-art" viewBox="0 0 360 420" role="img" aria-label="Glowing electric-blue bear in a defensive stance">
    <defs>
      <linearGradient id="bearStroke" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stopColor="#8cecff"/><stop offset=".48" stopColor="#398dff"/><stop offset="1" stopColor="#9b68ff"/></linearGradient>
      <radialGradient id="bearAura"><stop offset="0" stopColor="#1268ff" stopOpacity=".34"/><stop offset="1" stopColor="#071a49" stopOpacity="0"/></radialGradient>
      <filter id="bearGlow"><feGaussianBlur stdDeviation="5" result="blur"/><feMerge><feMergeNode in="blur"/><feMergeNode in="SourceGraphic"/></feMerge></filter>
    </defs>
    <ellipse cx="178" cy="222" rx="164" ry="180" fill="url(#bearAura)"/>
    <g fill="none" stroke="url(#bearStroke)" strokeLinecap="round" strokeLinejoin="round" filter="url(#bearGlow)">
      <path d="M76 329 Q48 305 55 264 L38 231 Q25 205 43 179 L58 157 Q47 125 70 99 Q91 76 122 83 Q145 49 181 61 Q211 40 241 67 Q274 62 293 91 Q320 108 307 143 Q331 166 318 199 L301 226 Q312 262 290 287 L281 327 Q259 350 224 337 L204 319 Q174 340 145 320 L119 342 Q94 348 76 329Z" strokeWidth="4"/>
      <path d="M74 139 Q42 124 53 91 Q64 58 100 72 Q120 80 119 105 M244 79 Q260 43 291 59 Q321 78 301 111" strokeWidth="5"/>
      <path d="M76 177 Q103 144 138 151 Q165 123 198 143 Q228 123 257 148 Q282 162 286 193 Q294 224 271 244 Q250 270 216 266 Q189 290 157 270 Q122 278 98 253 Q72 230 76 177Z" strokeWidth="3"/>
      <path d="M89 191 Q110 170 132 181 M145 168 Q164 155 184 169 M203 167 Q225 153 246 172 M111 226 Q140 246 163 229 M184 240 Q218 254 247 227" strokeWidth="2.5"/>
      <path d="M95 268 L77 306 M129 280 L119 324 M226 279 L241 323 M266 260 L286 300" strokeWidth="3"/>
      <path d="M105 116 Q120 100 139 111 M225 103 Q244 91 260 109 M275 190 Q290 204 280 220" strokeWidth="2"/>
      <path d="M125 204 L136 205 M232 202 L243 200" strokeWidth="6"/>
      <path d="M174 210 Q187 197 202 211 Q197 226 183 226Z" strokeWidth="3"/>
      <path d="M184 227 Q177 239 165 238 M190 229 Q202 241 216 236" strokeWidth="2"/>
      <path d="M38 355 Q112 382 178 359 Q246 384 322 350 M22 377 Q90 400 160 380 Q246 405 338 372" strokeWidth="1.5" opacity=".65"/>
    </g>
    <g fill="#9cecff" opacity=".9"><circle cx="82" cy="149" r="3"/><circle cx="281" cy="132" r="3"/><circle cx="58" cy="293" r="2"/><circle cx="301" cy="285" r="2"/></g>
  </svg>;
}

export function IntelligenceCenter() {
  const [filter,setFilter] = useState("All (18)");
  const [question,setQuestion] = useState("");
  const [answer,setAnswer] = useState("");
  const [showAll,setShowAll] = useState(false);
  const [theme,setTheme] = useState(false);
  const [alerts,setAlerts] = useState(false);
  const [period,setPeriod] = useState("Today");
  const [selected,setSelected] = useState("");
  const [marketRegime,setMarketRegime] = useState<"BULLISH"|"BEARISH">("BULLISH");
  const visible = useMemo(() => filter.startsWith("Breakouts") ? opportunities.filter(x=>x.tags.includes("Breakout")) : filter.startsWith("Earnings") ? opportunities.filter(x=>x.tags.includes("Earnings Play")) : filter.startsWith("RS") ? opportunities.filter(x=>x.tags.includes("Relative Strength")) : filter.startsWith("52W") ? opportunities.filter(x=>x.tags.includes("52W High")) : filter.startsWith("Pullbacks") ? opportunities.filter(x=>x.tags.includes("Pullback")) : opportunities, [filter]);
  const ask = (value:string) => { const q=value.trim(); if(!q) return; setQuestion(""); setAnswer("Demo research response: " + q + " — the reference screen’s sample market snapshot shows broadening participation, with Banking and Capital Goods leading. Connect verified market, news and strategy services to replace this illustrative response with source-linked analysis."); };
  return <div className={"ic-app" + (theme ? " ic-light" : "")}>
    <aside className="ic-sidebar">
      <div className="ic-brand"><div className="ic-logo" role="img" aria-label="AuraTrade"/><div><b>AuraTrade</b><small>INTELLIGENCE CREATES ALPHA</small></div></div>
      <nav className="ic-nav" aria-label="Intelligence navigation">
        {[
          { icon: BrainCircuit, label: "Intelligence Center", to: "/v2/intelligence-center" as const, active: true },
          { icon: Compass, label: "Opportunity Radar", to: "/v2/opportunities" as const },
          { icon: Activity, label: "Market Intelligence" },
          { icon: CandlestickChart, label: "Stock Matrix" },
          { icon: Layers3, label: "Strategy Studio" },
          { icon: Lightbulb, label: "Research Lab" },
          { icon: SlidersHorizontal, label: "Scoring Profiles" },
          { icon: Wallet, label: "Paper Trading" },
          { icon: TrendingUp, label: "Portfolio Intelligence" },
          { icon: ShieldCheck, label: "Risk Cockpit" },
          { icon: Sparkles, label: "Event Intelligence" },
          { icon: Bell, label: "Alerts Center" },
          { icon: Command, label: "Trade Journal" },
          { icon: Bot, label: "Aura AI" },
          { icon: Gauge, label: "Data Health", to: "/v2/dashboard" as const },
        ].map(({ icon: Icon, label, to, active = false }) => to ? (
          <Link key={label} to={to} className={"ic-navitem" + (active ? " active" : "")} aria-current={active ? "page" : undefined}>
            <Icon size={16} /><span>{label}</span>
          </Link>
        ) : (
          <button type="button" key={label} className="ic-navitem ic-navitem-disabled" disabled title="This V2 module is not available yet" aria-disabled="true">
            <Icon size={16} /><span>{label}</span><small>SOON</small>
          </button>
        ))}
      </nav>
      <div className="ic-mountain" aria-hidden="true"/>
      <div className="ic-motto">DISCIPLINE<br/>DATA<br/>INTELLIGENCE<br/>A BRIGHTER TOMORROW</div><div className="ic-version">v1.0.0</div>
    </aside>
    <header className="ic-topbar">
      <div className="ic-search"><Search size={17}/><input aria-label="Global search" placeholder="Ask Aura anything... (e.g. “Why is Reliance ranked #1 today?”)" value={question} onChange={e=>setQuestion(e.target.value)} onKeyDown={e=>{if(e.key==="Enter") ask(question);}}/><kbd>⌘ K</kbd></div>
      <div className="ic-tickers"><div><small>NIFTY</small><b>24,379.60 <em>+1.24%</em></b></div><div><small>BANKNIFTY</small><b>52,341.20 <em>+1.08%</em></b></div><div><small>INDIAVIX</small><b>12.34 <strong>−3.21%</strong></b></div></div>
      <button className="ic-topicon" aria-label="Notifications" onClick={()=>setAlerts(!alerts)}><Bell size={18}/><i/></button><button className="ic-topicon" aria-label="Toggle theme" onClick={()=>setTheme(!theme)}>{theme?<Moon size={19}/>:<Sun size={19}/>}</button><div className="ic-user"><span>A</span><b>Good Morning<br/>Anand</b></div>
      {alerts && <div className="ic-alert-pop"><b>Alerts Center</b><p>3 sample alerts · RBI policy tomorrow</p><button onClick={()=>setAlerts(false)}>Dismiss</button></div>}
    </header>
    <main className="ic-main">\n      <V2DataStatus/>
      <div className="ic-heading"><div className="ic-heading-mark"><BrainCircuit size={23}/></div><div><h1>Intelligence Center</h1><p>AI-powered market insights. Systematic strategies. Smarter decisions.</p></div><div className="ic-heading-right"><span>Tue, 26 Nov 2024</span><span>10:24 AM</span><b><i/> Markets Open</b><q>“Better Insights. Better Trades. A Smarter You.”</q></div></div>
      <section className="ic-overview">
        <article className="ic-panel ic-regime"><div className="ic-panel-head"><b>MARKET REGIME <CircleHelp size={13}/></b><span className="ic-live"><i/> Live</span></div><h2 className={"ic-regime-label " + (marketRegime === "BEARISH" ? "bearish" : "")} title="Click to preview the opposite market regime" onClick={()=>setMarketRegime(marketRegime === "BULLISH" ? "BEARISH" : "BULLISH")}>{marketRegime}</h2><div className="ic-confidence"><span>Confidence</span><div><b>87%</b><div className="ic-bars"><i/><i/><i/><i/><i/></div></div></div><div className="ic-regime-bottom"><Ring value={87}/><ul>{["NIFTY above 20 EMA","NIFTY above 50 EMA","Market breadth expansion","Strong sector participation","Volatility under control"].map(t=><li key={t}><CheckCircle2 size={14}/>{t}</li>)}</ul></div></article>
        <article className="ic-panel ic-story"><div className={"ic-bull" + (marketRegime === "BEARISH" ? " ic-bear" : "")} role="img" aria-label={marketRegime === "BEARISH" ? "Neon electric bear illustration" : "Blue neon charging bull illustration"}>{marketRegime === "BEARISH" && <BearArtwork/>}</div><div className="ic-story-copy"><div className="ic-story-top"><b>Today’s Market Story</b><span>AI Generated</span><ArrowRight size={15}/></div><h2>{marketRegime === "BEARISH" ? <>Risk Builds as<br/>Sellers Take Control</> : <>Strength Broadens as<br/>Financials Lead the Next Leg</>}</h2><p>{marketRegime === "BEARISH" ? "Selling pressure is broadening across sectors, with weaker breadth and defensive positioning taking priority. Momentum leaders are losing strength; protect capital, tighten risk limits and wait for confirmation before considering fresh entries." : "Capital is rotating into Banking and Capital Goods, with strong breadth and rising breakout participation. Relative strength leaders remain concentrated in Financials and Industrials. Volatility remains moderate, but tomorrow’s RBI policy announcement could introduce short-term uncertainty."}</p><div className="ic-story-tags">{marketRegime === "BEARISH" ? <><span className="bear-tag">↓ Defensive</span><span className="bear-tag">↓ Negative Breadth</span><span className="warn">⚠ Elevated Risk</span></> : <><span>♧ Banking</span><span>♨ Capital Goods</span><span>✓ Positive Breadth</span><span className="warn">♙ RBI Event Tomorrow</span></>}</div></div></article>
        <article className="ic-panel ic-engine"><div className="ic-panel-head"><b>OPPORTUNITY ENGINE <CircleHelp size={13}/></b><span className="ic-live"><i/> Live</span></div>{engineMetrics.map((x)=><div className="ic-engine-row" key={x.t}><IconTile tone={x.c}>{x.icon}</IconTile><div><b>{x.n}</b><small>{x.t}</small></div><div className="ic-progress"><small>{x.p}</small><i><span style={{width:x.p}}/></i></div></div>)}</article>
        <article className="ic-panel ic-indices"><div className="ic-panel-head"><b>KEY INDICES</b><ChevronRight size={15}/></div>{[{n:"NIFTY 50",v:"24,379.60",p:"+1.24%"},{n:"BANKNIFTY",v:"52,341.20",p:"+1.08%"},{n:"NIFTY MIDCAP 100",v:"57,221.45",p:"+0.82%"},{n:"NIFTY SMALLCAP 100",v:"18,412.30",p:"+0.76%"}].map(x=><div className="ic-index" key={x.n}><small>{x.n}</small><div><b>{x.v}</b><em>{x.p}</em></div><Sparkline/></div>)}</article>
      </section>
      <section className="ic-middle">
        <article className="ic-panel ic-opportunities"><div className="ic-section-head"><h2>Top Opportunities Today <ChevronRight size={16}/></h2><div className="ic-filters">{["All (18)","Breakouts (6)","Earnings (4)","RS Leaders (5)","52W High (3)","Pullbacks (4)"].map(x=><button key={x} className={filter===x?"selected":""} onClick={()=>setFilter(x)}>{x}</button>)}</div><button className="ic-link" onClick={()=>setShowAll(!showAll)}>{showAll?"Show Less":"View All"} <ArrowRight size={13}/></button></div><div className="ic-stock-grid">{(showAll?visible.concat(visible):visible).map((x,i)=><button className={"ic-stock-card " + x.tone + (selected===x.symbol?" chosen":"")} key={x.symbol+i} onClick={()=>setSelected(x.symbol)}><div className="ic-stock-title"><span className={"ic-stock-logo " + x.tone}>{x.symbol==="RELIANCE"?"R":x.symbol==="HDFCBANK"?"H":x.symbol==="LT"?"L":x.symbol==="ICICIBANK"?"I":"T"}</span><span><b>{x.symbol}</b><small>{x.name}</small></span><strong>{x.rank}</strong></div><div className="ic-price">{x.price}<em>{x.change}</em></div><Sparkline tone={x.tone} line={x.line}/><div className="ic-score"><div><small>Score</small><b>{x.score}</b></div><div><small>Confidence</small><b>{x.confidence}%</b></div></div><div className="ic-stock-tags">{x.tags.map(t=><span key={t}>{t}</span>)}</div><div className="ic-stock-foot"><b>↑ {x.delta}</b><span>View →</span></div></button>)}</div></article>
        <aside className="ic-panel ic-copilot"><div className="ic-copilot-title"><span><Sparkles size={20}/></span><div><b>Aura AI <i>BETA</i></b><small>Your investment research copilot</small></div></div><div className="ic-prompts">{prompts.map(p=><button key={p} onClick={()=>ask(p)}><MessageCircle size={13}/>{p}</button>)}</div>{answer && <div className="ic-answer"><button aria-label="Close answer" onClick={()=>setAnswer("")}><X size={12}/></button>{answer}</div>}<form className="ic-ask" onSubmit={e=>{e.preventDefault();ask(question);}}><input placeholder="Ask anything..." value={question} onChange={e=>setQuestion(e.target.value)}/><button aria-label="Send question"><Send size={15}/></button></form></aside>
      </section>
      <section className="ic-bottom">
        <article className="ic-panel ic-strategies"><div className="ic-section-head"><h2>Strategy Health Dashboard <span className="ic-live"><i/> Live</span></h2><button className="ic-link" onClick={()=>setAnswer("Strategy Health shows simulated health scores and signal counts in this reference build. Connect strategy validation APIs for live details.")}>View Details <ArrowRight size={13}/></button></div><div className="ic-strategy-grid">{strategies.map(s=><button className="ic-strategy" key={s.name} onClick={()=>setAnswer(s.name + ": health " + s.score + "%. " + s.signals + " active signals; year-to-date return " + s.return + ". Illustrative reference metrics.")}><b>{s.name} <ChevronRight size={12}/></b><small>Target&nbsp; <em>{s.target}</em></small><Ring value={s.score} tone={s.tone}/><div className="ic-mini-bars"><i/><i/><i/><i/><i/></div><div className="ic-strat-stats"><span><b>{s.signals}</b><small>Active Signals</small></span><span><b>{s.return}</b><small>YTD Return</small></span></div></button>)}</div></article>
        <article className="ic-panel ic-sectors"><div className="ic-section-head"><h2>Sector Leadership</h2><select value={period} onChange={e=>setPeriod(e.target.value)}><option>Today</option><option>1 Week</option><option>1 Month</option></select><button className="ic-link" onClick={()=>setAnswer("Sector leadership view: reference snapshot only. Live sector returns require a licensed market data feed.")}>View All <ArrowRight size={13}/></button></div><div className="ic-sector-body"><div className="ic-sector-list">{sectors.map(s=><div key={s.name}><span>{s.name}</span><b className={s.v.startsWith("-")?"negative":""}>{s.v}</b><i><span className={s.v.startsWith("-")?"negative":""} style={{width:s.w+"%"}}/></i></div>)}</div><div className="ic-breadth"><b>Market Breadth</b><Ring value={78} label="Advancing"/><div><strong>387</strong> Advances <em>113</em> Declines</div></div></div></article>
      </section>
      <div className="ic-demo-note"><LockKeyhole size={11}/> Reference snapshot / illustrative values — not a live market feed. No orders are placed from this screen.</div>
    </main>
  </div>;
}
