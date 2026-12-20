import { useRef } from "react";
import { Link } from "@tanstack/react-router";
import { CircleHelp, X, ArrowUpRight } from "lucide-react";
import { V2_NAVIGATION } from "./navigation";
const guides: Record<string, [string, string, (typeof V2_NAVIGATION)[number]["to"]]> = {
  "intelligence-center": [
    "Market overview",
    "Start with the session date and market regime. Review the market story, then compare individual setups.",
    "/v2/opportunities",
  ],
  opportunities: [
    "Explore setups",
    "Choose a trading horizon. Filter by strategy or symbol and open a result to inspect its plan. Ranks apply within a strategy.",
    "/v2/scanner",
  ],
  scanner: [
    "Screen stocks",
    "Pick a screen and review matching stocks. Compare candidates against the full index universe.",
    "/v2/stock-matrix",
  ],
  "stock-matrix": [
    "Compare stocks",
    "Search by symbol or company. Sort by a factor, then open a stock for its evidence.",
    "/v2/opportunities",
  ],
  stocks: [
    "Stock detail",
    "Check the session and price history before comparing the setup with other opportunities.",
    "/v2/opportunities",
  ],
  "decision-desk": [
    "Review proposals",
    "Confirm the paper account and deadline. Review size, entry and risk before choosing an action.",
    "/v2/paper",
  ],
  paper: [
    "Paper portfolio",
    "Select a paper account. Compare equity with the benchmark, then use the tabs to inspect holdings, orders and activity.",
    "/v2/decision-desk",
  ],
  alerts: [
    "Manage alerts",
    "Filter the inbox by category or unread status. Open a notification to review its source.",
    "/v2/decision-desk",
  ],
  "strategy-studio": [
    "Explore strategies",
    "Review a strategy’s rules and lifecycle. Use a backtest to examine its historical behavior.",
    "/v2/backtests",
  ],
  "strategy-builder": [
    "Build a strategy",
    "Define the selection rules and review the configuration before saving.",
    "/v2/strategy-studio",
  ],
  backtests: [
    "Test a strategy",
    "Choose a strategy and time period. Compare returns and drawdowns using the same assumptions.",
    "/v2/strategy-studio",
  ],
  "market-simulation": [
    "Replay a session",
    "Check the session and simulation status first. Replay results belong to the simulated environment.",
    "/v2/calendar",
  ],
  omega: [
    "Estimate sample size",
    "Check runner readiness. Enter effect size and variability in matching units, then set power and significance as fractions. Runs are synthetic.",
    "/v2/strategy-studio",
  ],
  calendar: [
    "Plan around sessions",
    "Review the trading calendar and data coverage before selecting a backtest period.",
    "/v2/dashboard",
  ],
  dashboard: [
    "Check coverage",
    "Look for stale data and gaps in the feed. Use Operations Center to investigate failed jobs.",
    "/v2/operations",
  ],
  operations: [
    "Investigate issues",
    "Review service status and recent job failures. Check the intelligence trace for details of an individual run.",
    "/v2/dashboard",
  ],
  "intelligence-trace": [
    "Trace a run",
    "Follow each stage of the run and check the first failed step.",
    "/v2/operations",
  ],
  accounts: [
    "Account controls",
    "Confirm the account name and status before changing automation. Platform controls can affect multiple accounts.",
    "/v2/paper",
  ],
  resolve: [
    "Find a stock",
    "Use the exchange symbol or company name. Refine ambiguous matches with the stock matrix.",
    "/v2/stock-matrix",
  ],
};
export function ScreenGuide({ path, owner }: { path: string; owner: boolean }) {
  const modal = useRef<HTMLDialogElement>(null);
  const guide = guides[path.startsWith("/v2/stocks/") ? "stocks" : (path.split("/").at(-1) ?? "")];
  if (!guide) return null;
  const [title, text, to] =
    !owner && path === "/v2/dashboard"
      ? ([
          "Check coverage",
          "Check the most recent session and feed status. Contact your workspace owner if the data is stale.",
          "/v2/calendar",
        ] as const)
      : guide;
  return (
    <>
      <button className="guideBtn" aria-label="Screen guide" onClick={() => modal.current?.showModal()}>
        <CircleHelp size={19} />
      </button>
      <dialog ref={modal} className="guideModal" aria-labelledby="guideTitle">
        <form method="dialog">
          <button aria-label="Close guide">
            <X size={20} />
          </button>
        </form>
        <small>SCREEN GUIDE</small>
        <h2 id="guideTitle">{title}</h2>
        <p>{text}</p>
        <Link to={to}>
          {V2_NAVIGATION.find((item) => item.to === to)?.label}
          <ArrowUpRight size={16} />
        </Link>
      </dialog>
    </>
  );
}
