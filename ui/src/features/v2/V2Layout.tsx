import { useState } from "react";
import { Link, Outlet, useRouterState } from "@tanstack/react-router";
import {
  Activity,
  Bell,
  Bot,
  BrainCircuit,
  CalendarDays,
  CandlestickChart,
  Command,
  Compass,
  Gauge,
  Layers3,
  Lightbulb,
  Search,
  ShieldCheck,
  SlidersHorizontal,
  Sun,
  TrendingUp,
  Wallet,
} from "lucide-react";
import "./intelligence-center-v2.css";

const navigation = [
  { icon: BrainCircuit, label: "Intelligence Center", to: "/v2/intelligence-center" as const },
  { icon: Compass, label: "Opportunity Radar", to: "/v2/opportunities" as const },
  { icon: Gauge, label: "Data Health", to: "/v2/dashboard" as const },
  { icon: Activity, label: "Market Intelligence", to: undefined },
  { icon: CandlestickChart, label: "Stock Matrix", to: undefined },
  { icon: Layers3, label: "Strategy Studio", to: undefined },
  { icon: Lightbulb, label: "Research Lab", to: undefined },
  { icon: SlidersHorizontal, label: "Scoring Profiles", to: undefined },
  { icon: Wallet, label: "Paper Trading", to: undefined },
  { icon: TrendingUp, label: "Portfolio Intelligence", to: undefined },
  { icon: ShieldCheck, label: "Risk Cockpit", to: undefined },
  { icon: CalendarDays, label: "Event Intelligence", to: undefined },
  { icon: Bell, label: "Alerts Center", to: undefined },
  { icon: Command, label: "Trade Journal", to: undefined },
  { icon: Bot, label: "Aura AI", to: undefined },
] as const;

export function V2Layout() {
  const path = useRouterState({ select: (s) => s.location.pathname });
  const [query, setQuery] = useState("");
  const [alerts, setAlerts] = useState(false);
  const [light, setLight] = useState(false);
  return (
    <div className={"v2-app" + (light ? " ic-light" : "")}>
      <aside className="ic-sidebar">
        <div className="ic-brand">
          <div className="ic-logo" role="img" aria-label="AuraTrade" />
          <div>
            <b>AuraTrade</b>
            <small>INTELLIGENCE CREATES ALPHA</small>
          </div>
        </div>
        <nav className="ic-nav" aria-label="AuraTrade navigation">
          {navigation.map(({ icon: Icon, label, to }) =>
            to ? (
              <Link
                key={label}
                to={to}
                className={"ic-navitem" + (path === to ? " v2-nav-active" : "")}
                aria-current={path === to ? "page" : undefined}
              >
                <Icon size={16} />
                <span>{label}</span>
              </Link>
            ) : (
              <button
                key={label}
                type="button"
                className="ic-navitem v2-nav-soon"
                disabled
                title="This V2 module is not available yet"
              >
                <Icon size={16} />
                <span>{label}</span>
                <small>SOON</small>
              </button>
            ),
          )}
        </nav>
        <div className="ic-mountain" aria-hidden="true" />
        <div className="ic-motto">
          DISCIPLINE
          <br />
          DATA
          <br />
          INTELLIGENCE
          <br />A BRIGHTER TOMORROW
        </div>
        <div className="ic-version">v2.0</div>
      </aside>
      <header className="ic-topbar">
        <div className="ic-search">
          <Search size={17} />
          <input
            aria-label="Global search"
            placeholder="Ask Aura anything..."
            value={query}
            onChange={(e) => {
              setQuery(e.target.value);
            }}
            onKeyDown={(e) => {
              if (e.key === "Enter") setQuery("");
            }}
          />
          <kbd>⌘ K</kbd>
        </div>
        <div className="ic-tickers">
          <div>
            <small>NIFTY</small>
            <b>
              — <em>Data unavailable</em>
            </b>
          </div>
          <div>
            <small>BANKNIFTY</small>
            <b>
              — <em>Data unavailable</em>
            </b>
          </div>
          <div>
            <small>INDIAVIX</small>
            <b>
              — <strong>Data unavailable</strong>
            </b>
          </div>
        </div>
        <button
          className="ic-topicon"
          aria-label="Notifications"
          onClick={() => {
            setAlerts(!alerts);
          }}
        >
          <Bell size={18} />
          <i />
        </button>
        <button
          className="ic-topicon"
          aria-label="Toggle theme"
          onClick={() => {
            setLight(!light);
          }}
        >
          <Sun size={19} />
        </button>
        <div className="ic-user">
          <span>A</span>
          <b>
            AuraTrade
            <br />
            Workspace
          </b>
        </div>
        {alerts && (
          <div className="ic-alert-pop">
            <b>Alerts Center</b>
            <p>No connected alert feed is available in this preview.</p>
            <button
              onClick={() => {
                setAlerts(false);
              }}
            >
              Dismiss
            </button>
          </div>
        )}
      </header>
      <div className="v2-route-content">
        <Outlet />
      </div>
    </div>
  );
}
