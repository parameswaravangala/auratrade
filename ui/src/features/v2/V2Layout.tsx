import { RealtimeProvider } from "@/features/realtime/RealtimeProvider";
import { NotificationBell } from "@/features/auth/NotificationBell";
import { UserMenu } from "@/features/auth/UserMenu";
import { useEffect, useState, type ReactNode } from "react";
import { Link, Outlet, useRouterState } from "@tanstack/react-router";
import { PanelLeftClose, PanelLeftOpen, Search, Sun, Menu, X, Moon } from "lucide-react";
import { Toaster } from "sonner";
import { useInstrumentIds, useMe, useMarketOverview } from "@/api/queries";
import { useInstrumentInterest, useRealtimePrice } from "@/features/realtime/realtime-context";
import { todayPct } from "@/features/realtime/realtime-prices";
import type { IndexQuote } from "@/api/schemas";
import { istHm } from "@/lib/time";
import { formatIndex, signedPct } from "./market-format";
import { LiveNewsButton } from "./LiveNews";
import { ScreenGuide } from "./ScreenGuide";
import { workspaceNavigation } from "./navigation";
import { CommandPalette } from "@/components/CommandPalette";
import "./intelligence-center-v2.css";
import "./workspace.css";
import "./compact-workspace.css";

const TICKER = ["NIFTY", "BANKNIFTY", "INDIA VIX"];

/** A live index value, or the end-of-day text when there is none. */
function TickerValue({ id, children }: { id: number | undefined; children: ReactNode }) {
  const live = useRealtimePrice(id);
  const pct = todayPct(live);
  if (!live?.price || !live.marketTime) return <>{children}</>;
  const old = live.status !== "RECENT_UNVERIFIED";
  return (
    <span title={old ? "No longer updating: the last value received" : "Live"}>
      {formatIndex(live.price)}{" "}
      {pct === null ? null : pct >= 0 ? <em>{signedPct(pct)}</em> : <strong>{signedPct(pct)}</strong>}
      {old && <small className="ic-ticker-eod"> at {istHm(new Date(live.marketTime))}</small>}
    </span>
  );
}

/** Live index values while the feed runs, else end-of-day closes from the market overview (ADR 0070). */
function TickerStrip() {
  const overview = useMarketOverview();
  const ids = useInstrumentIds(TICKER);
  useInstrumentInterest([...ids.values()]);
  const wanted = ["NIFTY", "BANKNIFTY"];
  const quotes: (IndexQuote | undefined)[] = [
    ...wanted.map((s) => overview.data?.indices.find((q) => q.symbol === s)),
    overview.data?.volatility ?? undefined,
  ];
  if (overview.data && ids.size === 0 && !quotes.some((q) => q?.loaded))
    return <span className="quoteNotice">EOD · No index prices</span>;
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
              <TickerValue id={ids.get(TICKER[i] ?? "")}>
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
              </TickerValue>
            </b>
          </div>
        );
      })}
    </div>
  );
}

export function V2Layout() {
  const path = useRouterState({ select: (s) => s.location.pathname });
  const owner = useMe().data?.role === "OWNER";
  const items = workspaceNavigation(owner);
  const [compact, setCompact] = useState(false);
  const [drawer, setDrawer] = useState(false);
  useEffect(() => {
    const escape = (e: KeyboardEvent) => {
      if (e.key === "Escape") setDrawer(false);
    };
    window.addEventListener("keydown", escape);
    return () => {
      window.removeEventListener("keydown", escape);
    };
  }, []);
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
    <RealtimeProvider>
      <div className={"v2-app" + (light ? " ic-light" : "") + (compact ? " compact-nav" : "")}>
        {drawer && (
          <button
            className="veil"
            aria-label="Dismiss navigation"
            onClick={() => {
              setDrawer(false);
            }}
          />
        )}
        <aside className={"ic-sidebar" + (drawer ? " expanded" : "")}>
          <div className="ic-brand">
            <div className="ic-logo" role="img" aria-label="AuraTrade" />
            <div>
              <b>AuraTrade</b>
              <small>MARKET WORKSPACE</small>
            </div>
          </div>

          <nav className="ic-nav" aria-label="AuraTrade navigation">
            {Array.from(new Set(items.map((i) => i.group))).map((group) => (
              <section key={group}>
                <h2>{group}</h2>
                {items
                  .filter((i) => i.group === group)
                  .map(({ icon: Icon, label, to }) => {
                    const active = path === to || path.startsWith(to + "/");
                    return (
                      <Link
                        key={to}
                        title={label}
                        aria-label={label}
                        to={to}
                        className={"ic-navitem" + (active ? " v2-nav-active" : "")}
                        aria-current={active ? "page" : undefined}
                        onClick={() => {
                          setDrawer(false);
                        }}
                      >
                        <Icon size={17} />
                        <span>{label}</span>
                      </Link>
                    );
                  })}
              </section>
            ))}
          </nav>
        </aside>
        <header className="ic-topbar">
          <button
            className="rail-toggle"
            aria-label={compact ? "Expand sidebar" : "Collapse sidebar"}
            title={compact ? "Expand sidebar" : "Collapse sidebar"}
            aria-expanded={!compact}
            onClick={() => {
              setCompact(!compact);
            }}
          >
            {compact ? <PanelLeftOpen size={19} /> : <PanelLeftClose size={19} />}
          </button>
          <button
            className="drawerToggle"
            aria-label="Navigation menu"
            aria-expanded={drawer}
            onClick={() => {
              setDrawer(!drawer);
            }}
          >
            {drawer ? <X /> : <Menu />}
          </button>
          <div className="ic-search">
            <Search size={17} />
            <input
              aria-label="Global search"
              placeholder="Search tools or stocks"
              value={query}
              onChange={(e) => {
                setQuery(e.target.value);
              }}
              onKeyDown={(e) => {
                if (e.key === "Enter") openPalette();
              }}
            />
            <button type="button" aria-label="Open command palette" onClick={openPalette}>
              <kbd>Ctrl K</kbd>
            </button>
          </div>
          <TickerStrip />
          <ScreenGuide key={path} path={path} />
          <LiveNewsButton className="ic-topicon" />
          <NotificationBell className="ic-topicon" />
          <button
            className="ic-topicon"
            aria-label="Toggle theme"
            onClick={() => {
              setLight(!light);
            }}
          >
            {light ? <Moon size={19} /> : <Sun size={19} />}
          </button>
          <UserMenu className="ic-user" />
        </header>
        <div className="v2-screen">
          <div className="v2-route-content" data-screen={path.split("/").at(2)}>
            <Outlet />
          </div>
        </div>
        <CommandPalette
          open={paletteOpen}
          onOpenChange={setPaletteOpen}
          query={paletteQuery}
          onQueryChange={setPaletteQuery}
          owner={owner}
          variant="v2"
        />
        <Toaster theme={light ? "light" : "dark"} position="bottom-right" />
      </div>
    </RealtimeProvider>
  );
}
