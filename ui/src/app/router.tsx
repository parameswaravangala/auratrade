import {
  createMemoryHistory,
  createRootRoute,
  createRoute,
  createRouter,
  redirect,
  type RouterHistory,
} from "@tanstack/react-router";
import { z } from "zod";
import { Shell } from "@/components/Shell";
import { AuthGate } from "@/features/auth/AuthGate";
import { ErrorState } from "@/components/States";
import { About } from "@/features/about/About";
import { DataCalendar } from "@/features/calendar/DataCalendar";
import { StockScanner } from "@/features/scanner/StockScanner";
import { OpportunityRadar } from "@/features/opportunities/OpportunityRadar";
import { OpportunityRadar as OpportunityRadarV2 } from "@/features/v2/OpportunityRadarV2";
import { DecisionDeskV2 } from "@/features/v2/DecisionDeskV2";
import { AlertsCenterV2 } from "@/features/v2/AlertsCenterV2";
import { MarketSimulationV2 } from "@/features/v2/MarketSimulationV2";
import { OwnerInOperations } from "@/features/v2/OwnerInOperations";
import { AREA_IDS } from "@/features/v2/operations-areas";
import { OperationsCenterV2 } from "@/features/v2/OperationsCenterV2";
import { IntelligenceTraceV2 } from "@/features/v2/IntelligenceTraceV2";
import { OwnerConsoleV2 } from "@/features/v2/OwnerConsoleV2";
import { PaperTradingV2 } from "@/features/v2/PaperTradingV2";
import { StockMatrixV2 } from "@/features/v2/StockMatrixV2";
import { StockDetailV2 } from "@/features/v2/StockDetailV2";
import { StrategyGate } from "@/features/gates/StrategyGate";
import { CommandCenter } from "@/features/command-center/CommandCenter";
import { ComingSoon } from "@/features/coming/ComingSoon";
import { Dossier } from "@/features/dossier/Dossier";
import { ApprovalQueue } from "@/features/paper/ApprovalQueue";
import { PaperPortfolio } from "@/features/paper/PaperPortfolio";
import { BacktestStudio } from "@/features/backtest/BacktestStudio";
import { StrategyCreationStudio } from "@/features/strategy-create/StrategyCreationStudio";
import { StrategyIntelligenceLab } from "@/features/strategy-lab/StrategyIntelligenceLab";
import { RANGES, type RangeKey } from "@/lib/candles";
import { IntelligenceCenter as IntelligenceCenterV2 } from "@/features/v2/IntelligenceCenterV2";
import { V2Dashboard } from "@/features/v2/V2Dashboard";
import { V2Layout } from "@/features/v2/V2Layout";
import { V2FeatureFrame } from "@/features/v2/V2FeatureFrame";
import { V2ResolvePage as V2ResolvePageView } from "@/features/v2/V2ResolvePage";

const rootRoute = createRootRoute({
  component: () => (
    <AuthGate>
      <Shell />
    </AuthGate>
  ),
});
const v2LayoutRoute = createRoute({ getParentRoute: () => rootRoute, id: "v2-layout", component: V2Layout });

const indexRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/",
  beforeLoad: () => redirect({ to: "/v2/intelligence-center", replace: true }),
});

const rangeKeys = Object.keys(RANGES) as [RangeKey, ...RangeKey[]];
const stockRanges = ["1M", "3M", "6M", "1Y", "3Y", "ALL"] as const;
const DossierSearch = z.object({
  symbol: z
    .string()
    .trim()
    .toUpperCase()
    .regex(/^[A-Z0-9&_.-]{1,30}$/)
    .optional()
    .catch(undefined),
  range: z.enum(rangeKeys).optional().catch(undefined),
});
export type DossierSearch = z.infer<typeof DossierSearch>;
const dossierRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/dossier",
  validateSearch: (s) => DossierSearch.parse(s),
  component: Dossier,
});

const PlaybookSearch = z.object({
  screen: z
    .string()
    .regex(/^[a-z0-9-]{1,60}$/)
    .optional()
    .catch(undefined),
});
const playbooksRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/playbooks",
  validateSearch: (s) => PlaybookSearch.parse(s),
  component: BacktestStudio,
});

const PaperSearch = z.object({ account: z.coerce.number().int().positive().optional().catch(undefined) });
const approvalsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/approvals",
  validateSearch: (s) => PaperSearch.parse(s),
  component: ApprovalQueue,
});
const portfolioRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/portfolio",
  validateSearch: (s) => PaperSearch.parse(s),
  component: PaperPortfolio,
});

const v2DashboardRoute = createRoute({
  getParentRoute: () => v2LayoutRoute,
  path: "/v2/dashboard",
  component: () => (
    <OwnerInOperations panel="sources">
      <V2Dashboard />
    </OwnerInOperations>
  ),
});
const v2IndexRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/v2",
  beforeLoad: () => redirect({ to: "/v2/intelligence-center", replace: true }),
});
const LegacySearch = z.object({ q: z.string().optional().catch(undefined) });
const legacyHomeRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/legacy",
  validateSearch: (s) => LegacySearch.parse(s),
  component: CommandCenter,
});

const intelligenceCenterRoute = createRoute({
  getParentRoute: () => v2LayoutRoute,
  path: "/v2/intelligence-center",
  component: IntelligenceCenterV2,
});

const opportunitiesRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/opportunities",
  component: OpportunityRadar,
});

const v2OpportunitiesRoute = createRoute({
  getParentRoute: () => v2LayoutRoute,
  path: "/v2/opportunities",
  validateSearch: (s) =>
    z
      .object({ horizon: z.enum(["swing", "intraday", "news", "omega"]).optional().catch(undefined) })
      .parse(s),
  component: OpportunityRadarV2,
});

const v2DecisionDeskRoute = createRoute({
  getParentRoute: () => v2LayoutRoute,
  path: "/v2/decision-desk",
  validateSearch: (s) => PaperSearch.parse(s),
  component: DecisionDeskV2,
});

const v2AlertsRoute = createRoute({
  getParentRoute: () => v2LayoutRoute,
  path: "/v2/alerts",
  component: AlertsCenterV2,
});

const v2OperationsRoute = createRoute({
  getParentRoute: () => v2LayoutRoute,
  path: "/v2/operations",
  validateSearch: (s) =>
    z
      .object({
        area: z.enum(AREA_IDS).optional().catch(undefined),
        panel: z.string().max(40).optional().catch(undefined),
      })
      .parse(s),
  component: OperationsPage,
});

// eslint-disable-next-line react-refresh/only-export-components -- Keep TanStack's typed search hook beside its route.
function OperationsPage() {
  return <OperationsCenterV2 {...v2OperationsRoute.useSearch()} />;
}

const v2AdministrationRoute = createRoute({
  getParentRoute: () => v2LayoutRoute,
  path: "/v2/operations/administration",
  beforeLoad: () =>
    redirect({ to: "/v2/operations", search: { area: "settings", panel: "reset" }, replace: true }),
});

const v2IntelligenceTraceRoute = createRoute({
  getParentRoute: () => v2LayoutRoute,
  path: "/v2/operations/intelligence-trace",
  validateSearch: (search) => z.object({ trace: z.uuid().optional().catch(undefined) }).parse(search),
  component: IntelligenceTracePage,
});

// eslint-disable-next-line react-refresh/only-export-components -- Keep TanStack's typed search hook beside its route.
function IntelligenceTracePage() {
  const { trace } = v2IntelligenceTraceRoute.useSearch();
  return <IntelligenceTraceV2 selected={trace} />;
}

const v2SimulationRoute = createRoute({
  getParentRoute: () => v2LayoutRoute,
  path: "/v2/market-simulation",
  component: MarketSimulationV2,
});

import { OmegaWorkspace } from "@/features/v2/OmegaHandoffPanel";
const omegaRoute = createRoute({
  getParentRoute: () => v2LayoutRoute,
  path: "/v2/omega",
  component: OmegaWorkspace,
});
const v2AccountsRoute = createRoute({
  getParentRoute: () => v2LayoutRoute,
  path: "/v2/accounts",
  component: OwnerConsoleV2,
});

const v2PaperRoute = createRoute({
  getParentRoute: () => v2LayoutRoute,
  path: "/v2/paper",
  validateSearch: (s) => PaperSearch.parse(s),
  component: PaperTradingV2,
});

const v2StockMatrixRoute = createRoute({
  getParentRoute: () => v2LayoutRoute,
  path: "/v2/stock-matrix",
  component: StockMatrixV2,
});

const v2StockRoute = createRoute({
  getParentRoute: () => v2LayoutRoute,
  path: "/v2/stocks/$symbol",
  validateSearch: (s) => z.object({ range: z.enum(stockRanges).optional().catch(undefined) }).parse(s),
  component: StockDetailV2,
});

const scannerRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/scanner",
  component: StockScanner,
});
const gatesRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/gates",
  component: StrategyGate,
});
const strategyLabRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/strategy-lab",
  component: StrategyIntelligenceLab,
});
const strategyDecisionsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/strategy-decisions",
  beforeLoad: () => redirect({ to: "/strategy-lab", replace: true }),
});
const strategyCreateRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/strategy-create",
  component: StrategyCreationStudio,
});

const calendarRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/calendar",
  component: DataCalendar,
});

const v2ScannerRoute = createRoute({
  getParentRoute: () => v2LayoutRoute,
  path: "/v2/scanner",
  component: () => (
    <V2FeatureFrame
      title="Approved strategy shortlist"
      description="Research names selected only by strategies that have passed their registered gate. This is not a trade approval."
    >
      <StockScanner />
    </V2FeatureFrame>
  ),
});
const v2StrategyStudioRoute = createRoute({
  getParentRoute: () => v2LayoutRoute,
  path: "/v2/strategy-studio",
  component: () => (
    <V2FeatureFrame title="Strategy Studio" showHeading={false}>
      <StrategyIntelligenceLab />
    </V2FeatureFrame>
  ),
});
const v2BacktestsRoute = createRoute({
  getParentRoute: () => v2LayoutRoute,
  path: "/v2/backtests",
  validateSearch: (s) => PlaybookSearch.parse(s),
  component: () => (
    <V2FeatureFrame title="Backtest Studio" showHeading={false}>
      <BacktestStudio />
    </V2FeatureFrame>
  ),
});
const v2StrategyBuilderRoute = createRoute({
  getParentRoute: () => v2LayoutRoute,
  path: "/v2/strategy-builder",
  component: () => (
    <V2FeatureFrame title="Strategy Builder" showHeading={false}>
      <StrategyCreationStudio />
    </V2FeatureFrame>
  ),
});
const v2CalendarRoute = createRoute({
  getParentRoute: () => v2LayoutRoute,
  path: "/v2/calendar",
  component: () => (
    <OwnerInOperations panel="calendar">
      <V2FeatureFrame
        title="Data & calendar"
        description="Inspect market-data freshness and the calendar coverage the platform can safely rely on."
      >
        <DataCalendar />
      </V2FeatureFrame>
    </OwnerInOperations>
  ),
});

// eslint-disable-next-line react-refresh/only-export-components -- Keep TanStack's typed search hook beside its route.
function V2ResolvePage() {
  const { q = "" } = v2ResolveRoute.useSearch();
  return <V2ResolvePageView query={q} />;
}

const v2ResolveRoute = createRoute({
  getParentRoute: () => v2LayoutRoute,
  path: "/v2/resolve",
  validateSearch: (s) => z.object({ q: z.string().trim().max(100).optional().catch(undefined) }).parse(s),
  component: V2ResolvePage,
});

const coming = (path: "/research" | "/agents") =>
  createRoute({ getParentRoute: () => rootRoute, path, component: () => <ComingSoon path={path} /> });

const aboutRoute = createRoute({ getParentRoute: () => rootRoute, path: "/about", component: About });

const routeTree = rootRoute.addChildren([
  indexRoute,
  v2IndexRoute,
  v2LayoutRoute.addChildren([
    v2DashboardRoute,
    intelligenceCenterRoute,
    v2OpportunitiesRoute,
    v2PaperRoute,
    v2OperationsRoute,
    v2AdministrationRoute,
    v2IntelligenceTraceRoute,
    v2SimulationRoute,
    v2AlertsRoute,
    omegaRoute,
    v2AccountsRoute,
    v2DecisionDeskRoute,
    v2StockRoute,
    v2StockMatrixRoute,
    v2ScannerRoute,
    v2StrategyStudioRoute,
    v2BacktestsRoute,
    v2StrategyBuilderRoute,
    v2CalendarRoute,
    v2ResolveRoute,
  ]),
  legacyHomeRoute,
  opportunitiesRoute,
  dossierRoute,
  coming("/research"),
  playbooksRoute,
  approvalsRoute,
  portfolioRoute,
  coming("/agents"),
  calendarRoute,
  scannerRoute,
  gatesRoute,
  strategyLabRoute,
  strategyDecisionsRoute,
  strategyCreateRoute,
  aboutRoute,
]);

export function makeRouter(history?: RouterHistory) {
  return createRouter({
    routeTree,
    defaultPreload: "intent",
    // A screen that throws shows an error inside the shell instead of blanking the app.
    defaultErrorComponent: ({ error, reset }) => <ErrorState error={error} onRetry={reset} />,
    defaultNotFoundComponent: () => <ErrorState error={new Error("No such screen.")} />,
    ...(history ? { history } : {}),
  });
}

/** For tests: a router that starts at `path` without touching the browser URL. */
export const testRouter = (path: string) => makeRouter(createMemoryHistory({ initialEntries: [path] }));

export const router = makeRouter();

declare module "@tanstack/react-router" {
  interface Register {
    router: typeof router;
  }
}
