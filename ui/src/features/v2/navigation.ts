import {
  BrainCircuit,
  Compass,
  ListOrdered,
  Grid3X3,
  ClipboardCheck,
  Wallet,
  Bell,
  Layers3,
  Workflow,
  FlaskConical,
  Orbit,
  CalendarDays,
  Gauge,
  Server,
  Users,
} from "lucide-react";
export const V2_NAVIGATION = [
  {
    group: "Markets",
    icon: BrainCircuit,
    label: "Intelligence Center",
    to: "/v2/intelligence-center" as const,
  },
  { group: "Markets", icon: Compass, label: "Opportunity Radar", to: "/v2/opportunities" as const },
  { group: "Markets", icon: ListOrdered, label: "Stock Scanner", to: "/v2/scanner" as const },
  { group: "Markets", icon: Grid3X3, label: "Stock Matrix", to: "/v2/stock-matrix" as const },
  { group: "Portfolio", icon: ClipboardCheck, label: "Decision Desk", to: "/v2/decision-desk" as const },
  { group: "Portfolio", icon: Wallet, label: "Paper Trading & Portfolio", to: "/v2/paper" as const },
  { group: "Portfolio", icon: Bell, label: "Alerts Center", to: "/v2/alerts" as const },
  { group: "Research", icon: Layers3, label: "Strategy Studio", to: "/v2/strategy-studio" as const },
  { group: "Research", icon: Workflow, label: "Strategy Builder", to: "/v2/strategy-builder" as const },
  { group: "Research", icon: FlaskConical, label: "Backtest Studio", to: "/v2/backtests" as const },
  { group: "Research", icon: FlaskConical, label: "Market Simulation", to: "/v2/market-simulation" as const },
  { group: "Research", icon: Orbit, label: "Omega Research", to: "/v2/omega" as const },
  { group: "Workspace", icon: CalendarDays, label: "Data & Calendar", to: "/v2/calendar" as const },
  { group: "Workspace", icon: Gauge, label: "Data Health", to: "/v2/dashboard" as const },
  { group: "Workspace", icon: Server, label: "Operations Center", to: "/v2/operations" as const },
  { group: "Workspace", icon: Users, label: "Accounts", to: "/v2/accounts" as const },
] as const;
export function workspaceNavigation(owner: boolean) {
  // An owner finds data health and the calendar under Operations, their one home (ADR 0094).
  const elsewhere: string[] = owner
    ? ["/v2/calendar", "/v2/dashboard"]
    : ["/v2/omega", "/v2/accounts", "/v2/operations"];
  return V2_NAVIGATION.filter((item) => !elsewhere.includes(item.to));
}
