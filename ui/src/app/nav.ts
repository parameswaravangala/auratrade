import {
  Activity,
  BriefcaseBusiness,
  CalendarRange,
  CircleCheckBig,
  Cpu,
  LineChart,
  Radar,
  ListOrdered,
  ShieldCheck,
  BrainCircuit,
  FlaskConical,
  Workflow,
  Sparkles,
  type LucideIcon,
} from "lucide-react";

export type NavItem = {
  to:
    | "/"
    | "/dossier"
    | "/opportunities"
    | "/research"
    | "/playbooks"
    | "/approvals"
    | "/portfolio"
    | "/agents"
    | "/calendar"
    | "/scanner"
    | "/gates"
    | "/strategy-lab"
    | "/strategy-create"
    | "/intelligence-center";
  label: string;
  subtitle: string;
  icon: LucideIcon;
  live: boolean;
};

/** Every screen in the cockpit (docs/ui/mockup.html). `live` screens use real backend data today. */
export const NAV: NavItem[] = [
  { to: "/", label: "Command center", subtitle: "systems, data, budget", icon: Activity, live: true },
  { to: "/intelligence-center", label: "Intelligence Center", subtitle: "market insights and systematic decisions", icon: BrainCircuit, live: false },
  {
    to: "/opportunities",
    label: "Opportunity radar",
    subtitle: "intraday signals and evidence",
    icon: Radar,
    live: true,
  },
  {
    to: "/dossier",
    label: "Instrument dossier",
    subtitle: "chart, provenance, copilot",
    icon: LineChart,
    live: true,
  },
  { to: "/research", label: "Research desk", subtitle: "news, themes, theses", icon: Sparkles, live: false },
  {
    to: "/strategy-lab",
    label: "Strategy Intelligence Lab",
    subtitle: "DNA, evolution, validation",
    icon: BrainCircuit,
    live: true,
  },
  {
    to: "/playbooks",
    label: "Backtest Studio",
    subtitle: "parallel runs and comparison",
    icon: FlaskConical,
    live: true,
  },
  {
    to: "/strategy-create",
    label: "Strategy Creation",
    subtitle: "design rules and risk",
    icon: Workflow,
    live: true,
  },
  {
    to: "/approvals",
    label: "Approval queue",
    subtitle: "you decide every paper order",
    icon: CircleCheckBig,
    live: true,
  },
  {
    to: "/portfolio",
    label: "Paper portfolio",
    subtitle: "positions and journal",
    icon: BriefcaseBusiness,
    live: true,
  },
  {
    to: "/agents",
    label: "Agent observatory",
    subtitle: "tiers, tokens, traces, evals",
    icon: Cpu,
    live: false,
  },
  {
    to: "/scanner",
    label: "Stock scanner",
    subtitle: "shortlist from approved strategies",
    icon: ListOrdered,
    live: true,
  },
  {
    to: "/gates",
    label: "Strategy gate",
    subtitle: "pre-registered pass checks",
    icon: ShieldCheck,
    live: true,
  },
  {
    to: "/calendar",
    label: "Data calendar",
    subtitle: "coverage and freshness",
    icon: CalendarRange,
    live: true,
  },
];
