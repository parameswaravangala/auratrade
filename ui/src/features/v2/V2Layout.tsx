import { RealtimeProvider } from "@/features/realtime/RealtimeProvider";
import { NotificationBell } from "@/features/auth/NotificationBell";
import { UserMenu } from "@/features/auth/UserMenu";
import { useEffect, useState } from "react";
import { Link, Outlet, useRouterState } from "@tanstack/react-router";
import { Search, Sun } from "lucide-react";
import { Toaster } from "sonner";
import { useMarketOverview } from "@/api/queries";
import type { IndexQuote } from "@/api/schemas";
import { formatIndex, signedPct } from "./market-format";
import { V2_NAVIGATION } from "./navigation";
import { CommandPalette } from "@/components/CommandPalette";
import "./intelligence-center-v2.css";

/** End-of-day closes from the market overview (ADR 0070); never a live quote. */
function TickerStrip() {
  const overview = useMarketOverview();
  const wanted = ["NIFTY", "BANKNIFTY"];
  const quotes: (IndexQuote | undefined)[] = [
    ...wanted.map((s) => overview.data?.indices.find((q) => q.symbol === s)),
    overview.data?.volatility ?? undefined,
  ];
  const names = ["NIFTY", "BANKNIFTY", "INDIAVIX"];
  return (
    <div
      className="ic-tickers"
      title={overview.data ? `End-of-day closes for ${overview.data.session}` : undefined}
    >
      {names.map((name, i) => {
        const q = quotes[i];
        return (
          <div key={name}>
            <small>
              {name}
              {q?.session && <span className="ic-ticker-eod"> · EOD {q.session.slice(5)}</span>}
            </small>
            <b>
              {q?.loaded && q.close != null ? (
                <>
                  {formatIndex(q.close)}
                  {q.changePct != null &&
                    (q.changePct >= 0 ? (
                      <em>{signedPct(q.changePct)}</em>
                    ) : (
                      <strong>{signedPct(q.changePct)}</strong>
                    ))}
                </>
              ) : (
                <>
                  — <em className="ic-ticker-na">{overview.isPending ? "Loading" : "Not loaded"}</em>
                </>
              )}
            </b>
          </div>
        );
      })}
    </div>
  );
}

export function V2Layout() {
  const path = useRouterState({ select: (s) => s.location.pathname });
  const [query, setQuery] = useState("");
  const [paletteQuery, setPaletteQuery] = useState("");
  const [light, setLight] = useState(false);
  const [paletteOpen, setPaletteOpen] = useState(false);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "k") {
        e.preventDefault();
        if (!paletteOpen) setPaletteQuery(query);
        setPaletteOpen(!paletteOpen);
      }
    };
    addEventListener("keydown", onKey);
    return () => {
      removeEventListener("keydown", onKey);
    };
  }, [paletteOpen, query]);
  const openPalette = () => {
    setPaletteQuery(query);
    setPaletteOpen(true);
  };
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
          {V2_NAVIGATION.map(({ icon: Icon, label, to }) =>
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
            placeholder="Search screens, symbols, or company names"
            value={query}
            onChange={(e) => {
              setQuery(e.target.value);
            }}
            onKeyDown={(e) => {
              if (e.key === "Enter") openPalette();
            }}
          />
          <kbd>Ctrl K</kbd>
        </div>
        <TickerStrip />
        <NotificationBell className="ic-topicon" />
        <button
          className="ic-topicon"
          aria-label="Toggle theme"
          onClick={() => {
            setLight(!light);
          }}
        >
          <Sun size={19} />
        </button>
        <UserMenu className="ic-user" />
      </header>
      <div className="v2-route-content">
        <RealtimeProvider>
          <Outlet />
        </RealtimeProvider>
      </div>
      <CommandPalette
        open={paletteOpen}
        onOpenChange={setPaletteOpen}
        query={paletteQuery}
        onQueryChange={setPaletteQuery}
        variant="v2"
      />
      <Toaster theme={light ? "light" : "dark"} position="bottom-right" />
    </div>
  );
}
