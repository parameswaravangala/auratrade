import clsx from "clsx";
import {
  Activity,
  ArrowUpRight,
  BrainCircuit,
  CheckCircle2,
  ChevronRight,
  CircleDot,
  Dna,
  FlaskConical,
  GitBranch,
  Layers3,
  LockKeyhole,
  Radar,
  ShieldAlert,
  Sparkles,
  Target,
  TrendingUp,
  XCircle,
} from "lucide-react";
import { useEffect, useState } from "react";
import { Link } from "@tanstack/react-router";
import {
  useApproveStrategy,
  useCancelExecutionJob,
  useDeployStrategyToPaper,
  useStrategyLifecycle,
  useSubmitGateJob,
} from "@/api/queries";
import { useExecutionJobStream } from "@/platform/jobs/useExecutionJobStream";
import { StrategyValidationJob } from "./StrategyValidationJob";
import { Panel } from "@/components/Panel";

type Strategy = {
  id: string;
  name: string;
  version: string;
  archetype: string;
  intent: string;
  horizon: string;
  risk: string;
  status: "research" | "validation";
  signal: string;
  entry: string;
  exit: string;
  failure: string;
  regimes: string[];
  factors: { name: string; weight: number; note: string }[];
  evolution: string;
};

const STRATEGIES: [Strategy, ...Strategy[]] = [
  {
    id: "momentum-breakout",
    name: "Momentum Breakout",
    version: "v1.0",
    archetype: "Trend capture",
    intent: "Capture fresh price expansion when demand overwhelms a well-defined resistance zone.",
    horizon: "3–15 sessions",
    risk: "Moderate",
    status: "validation",
    signal: "Close above a recent resistance zone with expanding participation.",
    entry: "Breakout confirmation; prefer a controlled retest rather than chasing an extended candle.",
    exit: "ATR-based protective stop, failed-breakout invalidation and a time stop.",
    failure: "Low-volume breakouts, broad-market distribution and late entries after an extended move.",
    regimes: ["Trending", "Early expansion"],
    factors: [
      { name: "Price structure", weight: 30, note: "Resistance break and close location" },
      { name: "Volume expansion", weight: 25, note: "Participation vs rolling baseline" },
      { name: "Trend alignment", weight: 20, note: "Moving-average structure" },
      { name: "Relative strength", weight: 15, note: "Outperformance vs benchmark" },
      { name: "Market regime", weight: 10, note: "Broad-market risk context" },
    ],
    evolution:
      "Review failed breakouts by market regime and volume quality. Test a retest-entry variant against the original before changing the parent.",
  },
  {
    id: "pullback-20ema",
    name: "20 EMA Pullback",
    version: "v1.0",
    archetype: "Trend continuation",
    intent: "Join established leaders after a measured retracement into a rising short-term trend.",
    horizon: "3–15 sessions",
    risk: "Moderate",
    status: "validation",
    signal: "Price retraces toward a rising 20 EMA while the larger trend remains constructive.",
    entry: "Reclaim of the pullback pivot with improving candle structure and volume.",
    exit: "Structure-based invalidation, ATR stop and maximum holding period.",
    failure: "Flat or falling averages, deep retracements and weak sector participation.",
    regimes: ["Trending", "Controlled consolidation"],
    factors: [
      { name: "Trend quality", weight: 30, note: "20 EMA slope and price alignment" },
      { name: "Pullback depth", weight: 25, note: "Distance from short-term trend" },
      { name: "Re-entry trigger", weight: 20, note: "Reclaim and candle quality" },
      { name: "Relative strength", weight: 15, note: "Leader retention during pullback" },
      { name: "Volume behavior", weight: 10, note: "Contraction then expansion" },
    ],
    evolution:
      "Compare shallow and deep pullback variants; reject variants that improve win rate only by worsening payoff or drawdown.",
  },
  {
    id: "relative-strength",
    name: "Relative Strength",
    version: "v1.0",
    archetype: "Leadership",
    intent: "Prioritise shares consistently outperforming the broad market and their peers.",
    horizon: "5–15 sessions",
    risk: "Moderate",
    status: "validation",
    signal: "Positive excess return across multiple lookbacks with constructive price structure.",
    entry: "Continuation trigger after leadership is confirmed; avoid buying an exhausted spike.",
    exit: "Relative-strength deterioration, trend failure or time stop.",
    failure: "Short-lived event spikes, benchmark rebound and sector-wide mean reversion.",
    regimes: ["Trending", "Sector leadership"],
    factors: [
      { name: "Excess return", weight: 35, note: "20/60-session benchmark-relative return" },
      { name: "Trend alignment", weight: 25, note: "Price and moving-average structure" },
      { name: "Consistency", weight: 20, note: "Leadership across lookbacks" },
      { name: "Volume confirmation", weight: 10, note: "Participation on up sessions" },
      { name: "Market regime", weight: 10, note: "Benchmark trend context" },
    ],
    evolution:
      "Add sector-relative strength when reliable sector benchmark history is available; keep it distinct from Nifty-relative strength.",
  },
  {
    id: "high-52w-momentum",
    name: "52-Week High Momentum",
    version: "v1.0",
    archetype: "Price discovery",
    intent: "Find sustained leaders approaching or clearing their yearly price highs.",
    horizon: "3–15 sessions",
    risk: "Moderate",
    status: "validation",
    signal: "Price consolidates near a rolling 52-week high and demand remains persistent.",
    entry: "New-high confirmation or orderly consolidation breakout with liquidity checks.",
    exit: "Failed breakout, volatility-adjusted stop or trend deterioration.",
    failure: "Illiquid spikes, corporate-action distortions and broad-market reversal.",
    regimes: ["Trending", "New leadership"],
    factors: [
      { name: "High proximity", weight: 30, note: "Distance from rolling 252-session high" },
      { name: "Momentum", weight: 25, note: "Multi-week price strength" },
      { name: "Volume quality", weight: 20, note: "Participation and persistence" },
      { name: "Trend alignment", weight: 15, note: "Moving-average structure" },
      { name: "Market regime", weight: 10, note: "Broad-market context" },
    ],
    evolution:
      "Separate genuine price discovery from one-day event gaps; evaluate consolidation duration and volume persistence.",
  },
];

const DEFAULT_STRATEGY = STRATEGIES[0];

type Tab = "overview" | "dna" | "evolution" | "validation";
const TABS: { id: Tab; label: string }[] = [
  { id: "overview", label: "Intelligence overview" },
  { id: "dna", label: "Strategy DNA" },
  { id: "evolution", label: "Evolution studio" },
  { id: "validation", label: "Validation & approval" },
];

export function StrategyIntelligenceLab() {
  const [selectedId, setSelectedId] = useState(DEFAULT_STRATEGY.id);
  const [tab, setTab] = useState<Tab>("overview");
  const strategy = STRATEGIES.find((s) => s.id === selectedId) ?? DEFAULT_STRATEGY;
  const [jobIds, setJobIds] = useState<Record<string, string>>(loadSavedValidationJobs);
  const activeJobId = jobIds[strategy.id] ?? null;
  const submitGate = useSubmitGateJob();
  const cancelJob = useCancelExecutionJob();
  const lifecycleQuery = useStrategyLifecycle(strategy.id);
  const approveStrategy = useApproveStrategy();
  const deployStrategy = useDeployStrategyToPaper();
  const stream = useExecutionJobStream(activeJobId);
  const jobRunning =
    !!activeJobId && (!stream.job || stream.job.status === "QUEUED" || stream.job.status === "RUNNING");
  const runGate = async () => {
    try {
      const submitted = await submitGate.mutateAsync({ strategyId: strategy.id });
      setJobIds((previous) => ({ ...previous, [strategy.id]: submitted.id }));
      localStorage.setItem("auratrade:strategy-validation:" + strategy.id, submitted.id);
    } catch {
      // The mutation error is rendered in the validation panel.
    }
  };
  const stopGate = async () => {
    if (!activeJobId) return;
    try {
      await cancelJob.mutateAsync(activeJobId);
    } catch {
      // The cancellation error is rendered in the validation panel.
    }
  };
  useEffect(() => {
    localStorage.setItem("auratrade:strategy-validation-jobs", JSON.stringify(jobIds));
  }, [jobIds]);

  return (
    <div className="grid gap-4" data-testid="strategy-intelligence-lab">
      <section className="relative overflow-hidden rounded-2xl border border-a/25 bg-[radial-gradient(ellipse_at_85%_0%,color-mix(in_srgb,var(--a)_17%,transparent),transparent_42%),linear-gradient(120deg,var(--s1),var(--s2))] p-4 sm:p-5">
        <div className="pointer-events-none absolute -right-8 -top-16 size-64 rounded-full border border-a/10" />
        <div className="pointer-events-none absolute -right-1 -top-9 size-48 rounded-full border border-b/10" />
        <div className="relative flex flex-wrap items-start justify-between gap-4">
          <div className="max-w-3xl">
            <div className="mb-2 flex items-center gap-2 text-[10px] font-semibold tracking-[.16em] text-a uppercase">
              <BrainCircuit size={14} /> AuraTrade intelligence systems
            </div>
            <h2 className="m-0 text-2xl font-semibold tracking-tight sm:text-3xl">
              Strategy Intelligence Lab
            </h2>
            <p className="mt-2 mb-0 max-w-2xl text-sm leading-relaxed text-tx2">
              Design, diagnose and evolve strategies as living systems. Every strategy has a DNA, a measurable
              edge, known failure conditions and an auditable path to activation.
            </p>
          </div>
          <div className="flex flex-wrap gap-2">
            <Link to="/v2/backtests" className="btn btn-sec inline-flex items-center gap-2">
              <FlaskConical size={15} /> Open backtest studio <ArrowUpRight size={14} />
            </Link>
            <button
              type="button"
              onClick={() => {
                setTab("validation");
              }}
              className="btn btn-pri inline-flex items-center gap-2"
            >
              Validation &amp; lifecycle <ArrowUpRight size={14} />
            </button>
          </div>
        </div>
        <div className="relative mt-5 grid grid-cols-2 gap-2 md:grid-cols-4">
          <HeroMetric icon={Layers3} label="Strategy systems" value="04" note="Registered in engine" />
          <HeroMetric
            icon={Activity}
            label="Validation state"
            value="In progress"
            note="No strategy assumed approved"
          />
          <HeroMetric
            icon={GitBranch}
            label="Evolution tracks"
            value="Ready to explore"
            note="Variants require evidence"
          />
          <HeroMetric
            icon={ShieldAlert}
            label="Activation control"
            value="Human-led"
            note="Approval gate remains mandatory"
          />
        </div>
      </section>

      <div className="grid gap-4 xl:grid-cols-[290px_minmax(0,1fr)]">
        <Panel title="Strategy constellation" badge={<span className="tag">4 systems</span>}>
          <div className="grid gap-1.5 p-3">
            {STRATEGIES.map((s, i) => {
              const active = s.id === selectedId;
              return (
                <button
                  key={s.id}
                  type="button"
                  onClick={() => {
                    setSelectedId(s.id);
                  }}
                  aria-pressed={active}
                  className={clsx(
                    "group rounded-xl border p-3 text-left transition",
                    active
                      ? "border-a/50 bg-a/10 shadow-[inset_0_0_24px_color-mix(in_srgb,var(--a)_6%,transparent)]"
                      : "border-line bg-s2/30 hover:border-line2 hover:bg-s2/70",
                  )}
                >
                  <div className="flex items-center gap-2">
                    <span
                      className={clsx(
                        "grid size-8 place-items-center rounded-lg",
                        active ? "bg-a/15 text-a" : "bg-s2 text-tx3",
                      )}
                    >
                      {i === 0 ? (
                        <Radar size={16} />
                      ) : i === 1 ? (
                        <Activity size={16} />
                      ) : i === 2 ? (
                        <TrendingUp size={16} />
                      ) : (
                        <Target size={16} />
                      )}
                    </span>
                    <span className="min-w-0 flex-1">
                      <span
                        className={clsx(
                          "block truncate text-xs font-semibold",
                          active ? "text-tx" : "text-tx2",
                        )}
                      >
                        {s.name}
                      </span>
                      <span className="block text-[10px] text-tx3">
                        {s.archetype} · {s.version}
                      </span>
                    </span>
                    <ChevronRight
                      size={14}
                      className={clsx("text-tx3 transition", active && "translate-x-0.5 text-a")}
                    />
                  </div>
                  <div className="mt-2 flex items-center justify-between">
                    <span className="text-[10px] text-tx3">{s.horizon}</span>
                    <span className="tag">
                      <span className="dot bg-warn" /> Validation
                    </span>
                  </div>
                </button>
              );
            })}
          </div>
          <div className="mx-3 mb-3 rounded-xl border border-dashed border-line2 p-3">
            <div className="flex items-center gap-2 text-xs font-medium text-tx2">
              <Sparkles size={14} className="text-a" /> Create a new intelligence
            </div>
            <p className="mt-1 mb-2 text-[11px] leading-relaxed text-tx3">
              Define a strategy's behavior, DNA, constraints and validation plan.
            </p>
            <Link to="/v2/strategy-builder" className="text-xs font-medium text-a hover:underline">
              Start in Strategy Creation Studio →
            </Link>
          </div>
        </Panel>

        <div className="grid min-w-0 content-start gap-4">
          <Panel
            title="Selected intelligence"
            badge={<span className="tag tag-a">{strategy.version}</span>}
            aside={
              <span className="inline-flex items-center gap-1.5">
                <span className="dot bg-warn" /> Research / validation
              </span>
            }
          >
            <div className="grid gap-3 p-4">
              <div className="flex flex-wrap items-start justify-between gap-3">
                <div>
                  <div className="text-[10px] font-semibold tracking-[.14em] text-a uppercase">
                    {strategy.archetype}
                  </div>
                  <h3 className="mt-1 mb-1 text-xl font-semibold">{strategy.name}</h3>
                  <p className="m-0 max-w-3xl text-sm leading-relaxed text-tx2">{strategy.intent}</p>
                </div>
                <div className="flex gap-2">
                  <span className="tag">{strategy.horizon}</span>
                  <span className="tag">Risk: {strategy.risk}</span>
                </div>
              </div>
              <div className="flex flex-wrap gap-1 border-b border-line">
                {TABS.map((t) => (
                  <button
                    key={t.id}
                    type="button"
                    onClick={() => {
                      setTab(t.id);
                    }}
                    className={clsx(
                      "border-b-2 px-3 py-2 text-xs transition",
                      tab === t.id ? "border-a text-a" : "border-transparent text-tx3 hover:text-tx2",
                    )}
                  >
                    {t.label}
                  </button>
                ))}
              </div>
              {tab === "overview" && <Overview strategy={strategy} />}
              {tab === "dna" && <DnaView strategy={strategy} />}
              {tab === "evolution" && <Evolution strategy={strategy} />}
              {tab === "validation" && (
                <>
                  <div className="border-t border-line pt-3">
                    <div className="mb-2 text-xs font-semibold text-tx2">
                      Selected strategy · {strategy.name}
                    </div>
                    <StrategyValidationJob
                      strategyName={strategy.name}
                      job={stream.job}
                      jobRunning={jobRunning}
                      connection={stream.connection}
                      error={
                        stream.error ??
                        submitGate.error?.message ??
                        cancelJob.error?.message ??
                        lifecycleQuery.error?.message ??
                        approveStrategy.error?.message ??
                        deployStrategy.error?.message ??
                        null
                      }
                      submitting={submitGate.isPending}
                      cancelling={cancelJob.isPending}
                      onRun={() => void runGate()}
                      onCancel={() => void stopGate()}
                      lifecycle={lifecycleQuery.data ?? []}
                      approving={approveStrategy.isPending}
                      deploying={deployStrategy.isPending}
                      onApprove={(approvedBy, note) => {
                        if (!activeJobId) return;
                        approveStrategy.mutate({
                          strategyId: strategy.id,
                          validationJobId: activeJobId,
                          approvedBy,
                          note,
                        });
                      }}
                      onDeploy={(lifecycleId, paperAccountId, deployedBy, note) => {
                        deployStrategy.mutate({
                          lifecycleId,
                          paperAccountId,
                          deployedBy,
                          note,
                          strategyId: strategy.id,
                        });
                      }}
                    />
                  </div>
                </>
              )}
            </div>
          </Panel>
          <div className="grid gap-4 md:grid-cols-2">
            <Panel title="Strategy lifecycle" badge={<span className="tag">governed</span>}>
              <div className="grid gap-3 p-4">
                <div className="grid grid-cols-4 gap-1.5">
                  {["Design", "Backtest", "Validate", "Approve"].map((s, i) => (
                    <div key={s} className="min-w-0">
                      <div
                        className={clsx(
                          "mb-1 grid size-7 place-items-center rounded-lg border",
                          i < 2 ? "border-a/30 bg-a/10 text-a" : "border-line bg-s2 text-tx3",
                        )}
                      >
                        {i < 2 ? (
                          <CheckCircle2 size={14} />
                        ) : i === 3 ? (
                          <LockKeyhole size={14} />
                        ) : (
                          <CircleDot size={14} />
                        )}
                      </div>
                      <div className="truncate text-[10px] text-tx2">{s}</div>
                    </div>
                  ))}
                </div>
                <p className="m-0 text-[11px] leading-relaxed text-tx3">
                  A strategy cannot be activated from this screen. Passing validation is necessary, but
                  activation still requires an explicit human approval workflow.
                </p>
              </div>
            </Panel>
            <Panel title="Intelligence guardrails" badge={<span className="tag tag-g">enforced</span>}>
              <div className="grid gap-2 p-4 text-xs text-tx2">
                <Guard icon={ShieldAlert} text="No strategy bypasses the pre-registered approval gate." />
                <Guard
                  icon={Activity}
                  text="Unavailable data is marked unknown, never silently scored as zero."
                />
                <Guard
                  icon={GitBranch}
                  text="Variants retain parent lineage and separate validation history."
                />
                <Guard
                  icon={LockKeyhole}
                  text="No direct order execution or automatic activation from the Lab."
                />
              </div>
            </Panel>
          </div>
        </div>
      </div>
    </div>
  );
}

function HeroMetric({
  icon: Icon,
  label,
  value,
  note,
}: {
  icon: typeof Activity;
  label: string;
  value: string;
  note: string;
}) {
  return (
    <div className="rounded-xl border border-line bg-s1/70 p-3">
      <div className="flex items-center gap-1.5 text-[10px] text-tx3">
        <Icon size={13} /> {label}
      </div>
      <div className="mt-1 text-sm font-semibold text-tx">{value}</div>
      <div className="mt-0.5 text-[10px] text-tx3">{note}</div>
    </div>
  );
}

function Overview({ strategy }: { strategy: Strategy }) {
  return (
    <div className="grid gap-3 md:grid-cols-2">
      <InfoBlock icon={Radar} title="Target behavior" body={strategy.signal} />
      <InfoBlock icon={Target} title="Entry logic" body={strategy.entry} />
      <InfoBlock icon={ShieldAlert} title="Exit & risk logic" body={strategy.exit} />
      <InfoBlock icon={XCircle} title="Known failure conditions" body={strategy.failure} />
      <div className="md:col-span-2 rounded-xl border border-line bg-s2/30 p-3">
        <div className="mb-2 text-[10px] font-semibold tracking-[.12em] text-tx3 uppercase">
          Preferred market regimes
        </div>
        <div className="flex flex-wrap gap-1.5">
          {strategy.regimes.map((r) => (
            <span key={r} className="tag tag-a">
              {r}
            </span>
          ))}
        </div>
      </div>
    </div>
  );
}

function DnaView({ strategy }: { strategy: Strategy }) {
  return (
    <div className="grid gap-3">
      <div className="flex items-center gap-2 text-xs text-tx2">
        <Dna size={15} className="text-a" />
        Factor composition · configured hypothesis, not measured performance
      </div>
      {strategy.factors.map((f) => (
        <div key={f.name} className="grid grid-cols-[minmax(110px,150px)_1fr_42px] items-center gap-3">
          <div>
            <div className="text-xs font-medium text-tx2">{f.name}</div>
            <div className="text-[10px] text-tx3">{f.note}</div>
          </div>
          <div className="h-2 overflow-hidden rounded-full bg-line">
            <div
              className="h-full rounded-full bg-gradient-to-r from-a to-b"
              style={{ width: `${f.weight}%` }}
            />
          </div>
          <div className="num text-right text-xs text-tx">{f.weight}%</div>
        </div>
      ))}
      <div className="mt-1 grid gap-2 sm:grid-cols-3">
        <InfoBlock
          icon={Activity}
          title="Risk personality"
          body="Moderate; long-only swing behavior. Position sizing and stops are controlled by the portfolio risk layer."
        />
        <InfoBlock
          icon={Target}
          title="Time horizon"
          body={strategy.horizon + "; no intraday or leveraged execution."}
        />
        <InfoBlock icon={ShieldAlert} title="Invalidation" body={strategy.failure} />
      </div>
    </div>
  );
}

function Evolution({ strategy }: { strategy: Strategy }) {
  const [variant, setVariant] = useState("baseline");
  const [diagnosis, setDiagnosis] = useState("regime");
  return (
    <div className="grid gap-3">
      <div className="rounded-xl border border-a/25 bg-a/5 p-3">
        <div className="flex items-center gap-2 text-xs font-semibold text-a">
          <Sparkles size={14} /> Evolution diagnosis
        </div>
        <p className="mt-1 mb-0 text-sm leading-relaxed text-tx2">{strategy.evolution}</p>
      </div>
      <div className="grid gap-3 md:grid-cols-2">
        <label className="grid gap-1 text-xs text-tx3">
          Diagnosis focus
          <select
            value={diagnosis}
            onChange={(e) => {
              setDiagnosis(e.target.value);
            }}
            className="rounded-lg border border-line2 bg-s2 px-3 py-2 text-tx"
          >
            <option value="regime">Market-regime sensitivity</option>
            <option value="entry">Entry timing & slippage</option>
            <option value="risk">Drawdown & risk behavior</option>
            <option value="false">False-positive signals</option>
          </select>
        </label>
        <label className="grid gap-1 text-xs text-tx3">
          Variant hypothesis
          <select
            value={variant}
            onChange={(e) => {
              setVariant(e.target.value);
            }}
            className="rounded-lg border border-line2 bg-s2 px-3 py-2 text-tx"
          >
            <option value="baseline">Parent baseline</option>
            <option value="confirmation">Confirmation / retest entry</option>
            <option value="volume">Volume-quality filter</option>
            <option value="regime">Regime-aware variant</option>
          </select>
        </label>
      </div>
      <div className="rounded-xl border border-line bg-s2/30 p-3">
        <div className="flex items-center gap-2 text-xs font-semibold">
          <GitBranch size={14} className="text-a" /> Variant workspace
        </div>
        <div className="mt-2 grid gap-2 sm:grid-cols-3">
          <div>
            <div className="text-[10px] text-tx3">Parent</div>
            <div className="text-xs text-tx">
              {strategy.name} · {strategy.version}
            </div>
          </div>
          <div>
            <div className="text-[10px] text-tx3">Selected hypothesis</div>
            <div className="text-xs text-tx">
              {variant === "baseline"
                ? "No changes"
                : variant === "confirmation"
                  ? "Retest confirmation"
                  : variant === "volume"
                    ? "Volume quality"
                    : "Regime-aware filter"}
            </div>
          </div>
          <div>
            <div className="text-[10px] text-tx3">Diagnosis</div>
            <div className="text-xs text-tx">
              {diagnosis === "regime"
                ? "Regime sensitivity"
                : diagnosis === "entry"
                  ? "Entry timing"
                  : diagnosis === "risk"
                    ? "Risk behavior"
                    : "False positives"}
            </div>
          </div>
        </div>
        <p className="mt-3 mb-0 text-[11px] text-tx3">
          This is a design workspace. Saving a variant and comparing measured results will be enabled when the
          versioned strategy API is connected; no strategy parameters are changed here.
        </p>
      </div>
    </div>
  );
}

function InfoBlock({ icon: Icon, title, body }: { icon: typeof Activity; title: string; body: string }) {
  return (
    <div className="rounded-xl border border-line bg-s2/30 p-3">
      <div className="mb-1.5 flex items-center gap-2 text-[10px] font-semibold tracking-[.1em] text-tx3 uppercase">
        <Icon size={13} className="text-a" /> {title}
      </div>
      <p className="m-0 text-xs leading-relaxed text-tx2">{body}</p>
    </div>
  );
}
function Guard({ icon: Icon, text }: { icon: typeof Activity; text: string }) {
  return (
    <div className="flex items-start gap-2">
      <Icon size={14} className="mt-0.5 shrink-0 text-up" />
      <span>{text}</span>
    </div>
  );
}

function loadSavedValidationJobs(): Record<string, string> {
  const jobs: Record<string, string> = {};
  for (const strategy of STRATEGIES) {
    const id = localStorage.getItem("auratrade:strategy-validation:" + strategy.id);
    if (id) jobs[strategy.id] = id;
  }
  return jobs;
}
