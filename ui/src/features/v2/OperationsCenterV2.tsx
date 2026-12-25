import { useState } from "react";
import { Link, useNavigate } from "@tanstack/react-router";
import {
  Activity,
  Database,
  House,
  ListChecks,
  Newspaper,
  Server,
  SlidersHorizontal,
  type LucideIcon,
} from "lucide-react";
import { ApiError } from "@/api/client";
import { useFeedMonitorStatus, useMe, useOperationsOverview, useOpsExplain } from "@/api/queries";
import { BackfillAdmin, CalendarAdmin, ResetAdmin, TrackBAdmin } from "./AdministrationPanel";
import { EodIntelligenceReport } from "./EodIntelligenceReport";
import { EventLineage } from "./IntelligenceTraceV2";
import { JobActivity, useJobHolds } from "./JobControls";
import { AllJobs, BackfillQueue, LongRuns, PastRuns } from "./JobsPanels";
import { LearningPanel } from "./LearningPanel";
import { CalendarHealth, IndiaInflation, PriceFreshness, PriceHistory, ReleaseTimes } from "./OperationsData";
import { Attention, PlatformStatus, Today, Tonight } from "./OperationsHome";
import { NewsPublication, NewsReview, NewsSpeed, NewsValidation, ShareNews } from "./OperationsNews";
import { OperationsPanels, type OpsPanel } from "./OperationsPanels";
import { Backtests, Reliability, StartupFlow, Strategies } from "./OperationsRecords";
import { RealtimeDelivery, Resources, Services } from "./OperationsSystem";
import { OpsCopilotPanel } from "./OpsCopilotPanel";
import { livePriceWords, SourceList } from "./SourceControls";
import { SettingsPanel, SourceSchedules } from "./WorkspacePanel";
import { AREAS, AREA_IDS, mayLeave, type Area } from "./operations-areas";
import "./operations-center-v2.css";
import "./job-controls.css";
import "./administration.css";
import "./operations-layout.css";

const ICONS: Record<Area, LucideIcon> = {
  home: House,
  jobs: ListChecks,
  data: Database,
  news: Newspaper,
  strategies: Activity,
  system: Server,
  settings: SlidersHorizontal,
};
type Go = (area: Area, panel?: string) => void;

/** Short facts whose home is another area: a word and the way there, never the list again. */
function Elsewhere() {
  const feed = useFeedMonitorStatus().data?.feed;
  const holds = useJobHolds();
  const live = feed ? livePriceWords(feed) : { text: "not known", level: "off" };
  return (
    <ul className="ops-elsewhere" aria-label="In other areas">
      <li>
        <Link to="/v2/operations" search={{ area: "data", panel: "sources" }}>
          Live prices
        </Link>
        <span className={`oc-text-${live.level}`}>{live.text}</span>
      </li>
      {!holds.missing && (
        <li>
          <Link to="/v2/operations" search={{ area: "jobs", panel: "all" }}>
            Jobs turned off
          </Link>
          <span className={holds.active.length > 0 ? "oc-text-warn" : ""}>
            {holds.ready
              ? holds.active.length > 0
                ? holds.active.map((h) => h.name).join(", ")
                : "none"
              : "not known"}
          </span>
        </li>
      )}
    </ul>
  );
}

function HomeArea({ focus }: { focus?: string }) {
  const q = useOperationsOverview();
  const explain = useOpsExplain();
  const [selected, setSelected] = useState<string | null>(null);
  const o = q.data;
  const missing = q.error instanceof ApiError && q.error.status === 404;
  const wait = q.isPending ? (
    <p className="oc-muted">Loading…</p>
  ) : missing ? (
    <p className="oc-muted">This server has no overview. The other areas still work.</p>
  ) : (
    <p className="oc-text-fail">The overview is unavailable. {q.error?.message}</p>
  );
  const panels: OpsPanel[] = [
    {
      id: "status",
      title: "Is everything working?",
      about: "The platform's own checks and today's counts",
      body: o ? (
        <PlatformStatus o={o}>
          <Elsewhere />
        </PlatformStatus>
      ) : (
        <>
          {wait}
          <Elsewhere />
        </>
      ),
    },
    {
      id: "attention",
      title: "Needs your attention",
      about: "Problems that are open now",
      meta: o && `${String(o.alerts.length)} open`,
      half: true,
      body: o ? (
        <Attention
          o={o}
          explain={explain}
          onExplain={(job) => {
            setSelected(job);
            explain.mutate(job);
          }}
        />
      ) : (
        wait
      ),
    },
    {
      id: "today",
      title: "What happened today",
      about: "Every run of the day, newest first",
      meta: o?.day,
      half: true,
      body: o ? <Today o={o} /> : wait,
    },
    {
      id: "tonight",
      title: "Tonight's steps",
      about: "The evening jobs in order; each waits for the one before",
      meta: o && `Session ${o.day}`,
      body: o ? <Tonight o={o} explain={explain} selected={selected} onSelect={setSelected} /> : wait,
    },
    {
      id: "ask",
      title: "Ask about operations",
      about: "A local model answers from this page's facts and changes nothing",
      closed: true,
      body: <OpsCopilotPanel />,
    },
  ];
  return (
    <>
      <OperationsPanels area="home" focus={focus} panels={panels} />
      {o && (
        <footer className="oc-notes">
          {o.notes.map((n) => (
            <span key={n}>{n}</span>
          ))}
        </footer>
      )}
    </>
  );
}

function panelsOf(area: Exclude<Area, "home">, go: Go): OpsPanel[] {
  switch (area) {
    case "jobs":
      return [
        {
          id: "all",
          title: "All jobs",
          about: "Turn a job on or off, run it now, or open it for details",
          body: <AllJobs />,
        },
        {
          id: "history",
          title: "History and run again",
          about: "What one job did in a chosen period, and running past dates again",
          body: <PastRuns />,
        },
        {
          id: "long",
          title: "Long runs",
          about: "Strategy checks and other work that takes minutes or hours",
          body: <LongRuns />,
        },
        {
          id: "changes",
          title: "Who changed what",
          about: "Jobs that were run, paused or turned off by hand",
          closed: true,
          body: (
            <div className="jobTools">
              <JobActivity />
            </div>
          ),
        },
        {
          id: "startup",
          title: "What runs after a restart",
          about: "The catch-up steps and their last result",
          closed: true,
          body: <StartupFlow />,
        },
      ];
    case "data":
      return [
        {
          id: "sources",
          title: "Data sources",
          about: "Live prices, news and economic data, each with its switch",
          body: <SourceList />,
        },
        {
          id: "prices",
          title: "How fresh are the prices?",
          about: "The last stored day, and the shares that are behind",
          half: true,
          body: <PriceFreshness />,
        },
        {
          id: "calendar",
          title: "Trading calendar",
          about: "Market days and holidays, and importing a new year",
          half: true,
          body: (
            <>
              <CalendarHealth />
              <CalendarAdmin />
            </>
          ),
        },
        {
          id: "fill",
          title: "Fill missing data",
          about: "Find missing prices, load them, and follow the requests",
          body: (
            <>
              <BackfillQueue />
              <BackfillAdmin />
            </>
          ),
        },
        {
          id: "history",
          title: "Price history",
          about: "How complete the older daily prices are, year by year",
          closed: true,
          body: <PriceHistory />,
        },
        {
          id: "releases",
          title: "Release times to confirm",
          about: "News whose public release time still needs proof",
          closed: true,
          body: <ReleaseTimes />,
        },
        {
          id: "cpi",
          title: "India inflation (CPI)",
          about: "Look up one month",
          closed: true,
          body: <IndiaInflation />,
        },
      ];
    case "news":
      return [
        {
          id: "review",
          title: "Waiting for your review",
          about: "Drafts a person has to approve, reject or send back",
          body: <NewsReview />,
        },
        {
          id: "evening",
          title: "Evening report",
          about: "The day's checked news in one report",
          body: <EodIntelligenceReport />,
        },
        {
          id: "speed",
          title: "How fast news arrives",
          about: "From publication to our screens, last 24 hours",
          body: <NewsSpeed />,
        },
        {
          id: "trace",
          title: "Trace one news item",
          about: "Every step an item went through, and why",
          closed: true,
          body: (
            <>
              <EventLineage />
              <Link className="ops-link" to="/v2/operations/intelligence-trace">
                Open the full trace page
              </Link>
            </>
          ),
        },
        {
          id: "publish",
          title: "What may be shown",
          about: "Checked news, and whether unchecked news may be previewed",
          half: true,
          closed: true,
          body: <NewsPublication />,
        },
        {
          id: "checking",
          title: "Automatic checking",
          about: "Send news to the specialist check by itself",
          half: true,
          closed: true,
          body: <NewsValidation />,
        },
        {
          id: "shares",
          title: "Upstox share news",
          about: "Headlines for the shares on the configured list",
          closed: true,
          body: <ShareNews />,
        },
      ];
    case "strategies":
      return [
        {
          id: "health",
          title: "Strategy health",
          about: "Each strategy's stage and its last check",
          body: <Strategies />,
        },
        {
          id: "backtests",
          title: "Backtests",
          about: "Recent tests on past prices",
          closed: true,
          body: <Backtests />,
        },
        {
          id: "learning",
          title: "Learning experiments",
          about: "Research models that never trade",
          closed: true,
          body: (
            <LearningPanel
              configure={() => {
                go("settings", "learning");
              }}
              openJobs={() => {
                go("jobs", "history");
              }}
            />
          ),
        },
        {
          id: "omega",
          title: "OMEGA paper trades and forecasts",
          about: "Let OMEGA propose paper trades on one account, and its daily top ten",
          closed: true,
          body: <TrackBAdmin />,
        },
      ];
    case "system":
      return [
        {
          id: "services",
          title: "Services",
          about: "The parts the platform needs",
          half: true,
          body: <Services />,
        },
        {
          id: "resources",
          title: "Memory and disk",
          about: "How much the server uses",
          half: true,
          body: <Resources />,
        },
        {
          id: "delivery",
          title: "Live updates to screens",
          about: "Messages sent to open pages since the server started",
          half: true,
          body: <RealtimeDelivery />,
        },
        {
          id: "speed",
          title: "Speed and reliability",
          about: "Jobs that failed or took unusually long",
          closed: true,
          body: <Reliability />,
        },
      ];
    case "settings":
      return [
        {
          id: "limits",
          title: "Alerts and limits",
          about: "When something counts as needing a look",
          body: <SettingsPanel scope="monitoring" />,
        },
        {
          id: "topics",
          title: "World news topics",
          about: "Which country and topic to collect",
          closed: true,
          body: <SettingsPanel scope="discovery" />,
        },
        {
          id: "backtests",
          title: "Backtest defaults",
          about: "Capital, costs and risk a new test starts with",
          closed: true,
          body: <SettingsPanel scope="backtests" />,
        },
        {
          id: "learning",
          title: "Learning rules",
          about: "How research models are trained",
          closed: true,
          body: <SettingsPanel scope="learning" />,
        },
        {
          id: "schedules",
          title: "Source changes",
          about: "Who changed a source's switch or schedule, and going back",
          closed: true,
          body: <SourceSchedules />,
        },
        {
          id: "reset",
          title: "Paper account reset",
          about: "Start paper accounts again; a backup is taken first",
          closed: true,
          body: <ResetAdmin />,
        },
      ];
  }
}

/** Owner only: how the platform runs, in seven areas (ADR 0094). The server checks the role. */
export function OperationsCenterV2(props: { area?: Area; panel?: string }) {
  const me = useMe();
  if (me.isPending) return null;
  return me.data?.role === "OWNER" ? (
    <OwnerView {...props} />
  ) : (
    <p className="oc-muted p-4">Only an owner can use the Operations Center.</p>
  );
}

function OwnerView({ area = "home", panel }: { area?: Area; panel?: string }) {
  const navigate = useNavigate();
  const q = useOperationsOverview();
  const go: Go = (next, focus) => {
    if (!mayLeave(document)) return;
    void navigate({ to: "/v2/operations", search: { area: next, ...(focus ? { panel: focus } : {}) } });
  };
  const o = q.data;
  const open = o?.alerts.filter((a) => a.level === "FAIL" || a.level === "WARN").length ?? 0;
  const key = `${area} ${panel ?? ""}`;
  return (
    <div className="oc ops">
      <header className="ops-top">
        <h1>Operations Center</h1>
        {o && area !== "home" && (
          <span className={`oc-pill oc-pill-${o.status.toLowerCase()}`}>{o.headline}</span>
        )}
      </header>
      <div className="ops-frame">
        <nav aria-label="Operations areas">
          {AREA_IDS.map((id) => {
            const Icon = ICONS[id];
            return (
              <button
                key={id}
                type="button"
                aria-current={id === area ? "page" : undefined}
                onClick={() => {
                  if (id !== area) go(id);
                }}
              >
                <Icon size={18} aria-hidden />
                <span>{AREAS[id].label}</span>
                {id === "home" && open > 0 && (
                  <span className="ops-count" title={`${String(open)} need attention`}>
                    {open}
                  </span>
                )}
              </button>
            );
          })}
        </nav>
        <div className="ops-main">
          {area === "home" ? (
            <HomeArea key={key} focus={panel} />
          ) : (
            <OperationsPanels key={key} area={area} focus={panel} panels={panelsOf(area, go)} />
          )}
        </div>
      </div>
    </div>
  );
}
