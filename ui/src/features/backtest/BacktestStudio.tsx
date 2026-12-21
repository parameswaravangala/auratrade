import { z } from "zod";
import { ApiError, getJson } from "@/api/client";
import { useMe } from "@/api/queries";
import { useQuery } from "@tanstack/react-query";
import { useCallback, useEffect, useState, type ReactNode } from "react";
import { CheckCircle2, FlaskConical, Layers3, Play, ShieldCheck } from "lucide-react";
import { useScreens, useShortlist, useSubmitPortfolioJob, type PortfolioJobParams } from "@/api/queries";
import type { ExecutionJob, ScreenInfo } from "@/api/schemas";
import { Panel } from "@/components/Panel";
import { ErrorState, Loading } from "@/components/States";
import { BacktestJobCard } from "./BacktestJobCard";

/** The Radar as a backtest entry source (backend `selection.RadarReplay`). */
const RADAR_SOURCE: ScreenInfo = {
  name: "discovery-radar",
  description:
    "Radar: the discovery ranking replayed day by day (score 60+ with a pattern tag, best first). Not a screen.",
  lookback: 253,
};

const DEFAULTS = {
  initialCapital: 1_000_000,
  maxPositionPct: 20,
  slippageBps: 5,
  from: "2021-01-01",
  atrMultiple: 2,
  maxHold: 15,
  riskPct: 0.5,
  maxPositions: 3,
  regime: false,
  costs: true,
};
type Draft = typeof DEFAULTS & { to: string };
type SubmittedJob = { id: string; screen: string; from: string; to: string };

export function BacktestStudio() {
  const owner = useMe().data?.role === "OWNER";
  const preset = useQuery({
    queryKey: ["backtest-preset"],
    enabled: owner,
    retry: false,
    queryFn: ({ signal }) =>
      getJson(
        "/api/v1/operations/configuration?scope=backtests",
        z
          .array(z.unknown())
          .transform((rows) => rows.slice(0, 1))
          .pipe(
            z.array(
              z.object({
                revision: z.number(),
                settings: z.object({
                  initialCapital: z.number(),
                  maxPositionPct: z.number(),
                  slippageBps: z.number(),
                  riskBps: z.number(),
                  atrTenths: z.number(),
                  maxPositions: z.number(),
                  maxHold: z.number(),
                  regime: z.boolean(),
                  costs: z.boolean(),
                }),
              }),
            ),
          ),
        { signal },
      ),
  });
  const current = preset.data?.[0];

  const screens = useScreens();
  // The Radar replays as an entry source next to the screens (ADR 0083; pre-registered 2026-12-04).
  const available = screens.data ? [...screens.data, RADAR_SOURCE] : [];
  const [selected, setSelected] = useState<string[]>([]);
  // The latest session comes from a real screen's shortlist; the Radar has none.
  const dateProbe = useShortlist(selected.find((s) => s !== RADAR_SOURCE.name) ?? screens.data?.[0]?.name);
  const latestSession = dateProbe.data?.asOf;
  const [draft, setDraft] = useState<Draft>({ ...DEFAULTS, to: "" });
  const [submitted, setSubmitted] = useState<SubmittedJob[]>(loadSavedJobs);
  const [statuses, setStatuses] = useState<Record<string, ExecutionJob["status"]>>({});
  const [submissionErrors, setSubmissionErrors] = useState<string[]>([]);
  const [isSubmitting, setIsSubmitting] = useState(false);
  const [tab, setTab] = useState<"overview" | "results">("overview");
  const submitJob = useSubmitPortfolioJob();

  useEffect(() => {
    localStorage.setItem("auratrade:backtest-studio:jobs", JSON.stringify(submitted));
  }, [submitted]);

  const running = Object.values(statuses).filter((s) => s === "QUEUED" || s === "RUNNING").length;
  const completed = Object.values(statuses).filter((s) => s === "COMPLETED").length;
  const failed = Object.values(statuses).filter((s) => s === "FAILED" || s === "CANCELLED").length;

  const toggle = (name: string) => {
    setSelected((old) =>
      old.includes(name) ? old.filter((x) => x !== name) : old.length < 4 ? [...old, name] : old,
    );
  };

  const onStatus = useCallback((id: string, status: ExecutionJob["status"]) => {
    setStatuses((old) => (old[id] === status ? old : { ...old, [id]: status }));
  }, []);

  const assumptionsValid =
    Number.isInteger(draft.initialCapital) &&
    draft.initialCapital >= 1 &&
    draft.initialCapital <= 1000000000 &&
    Number.isInteger(draft.slippageBps) &&
    draft.slippageBps >= 0 &&
    draft.slippageBps <= 1000 &&
    Number.isInteger(draft.maxPositionPct) &&
    draft.maxPositionPct >= 1 &&
    draft.maxPositionPct <= 100;
  const unavailable = screens.error instanceof ApiError && screens.error.code === "FEATURE_DISABLED";
  const end = draft.to || latestSession;
  const reversed = Boolean(end && draft.from && draft.from > end);
  const run = async () => {
    const to = draft.to || latestSession;
    if (
      unavailable ||
      reversed ||
      !draft.from ||
      !assumptionsValid ||
      !to ||
      selected.length === 0 ||
      isSubmitting
    )
      return;
    setIsSubmitting(true);
    setSubmissionErrors([]);
    setSubmitted([]);
    setStatuses({});
    setTab("results");

    const requests = selected.map(async (screen) => {
      const params: PortfolioJobParams = {
        screen,
        from: draft.from,
        to,
        initialCapital: draft.initialCapital,
        maxPositions: draft.maxPositions,
        riskPct: draft.riskPct,
        maxPositionPct: draft.maxPositionPct,
        atrMultiple: draft.atrMultiple,
        maxHold: draft.maxHold,
        slippageBps: draft.slippageBps,
        costs: draft.costs,
        regime: draft.regime,
      };
      try {
        const job = await submitJob.mutateAsync(params);
        setSubmitted((old) => [...old, { id: job.id, screen, from: draft.from, to }]);
        setStatuses((old) => ({ ...old, [job.id]: job.status }));
      } catch (error) {
        setSubmissionErrors((old) => [
          ...old,
          screen + ": " + (error instanceof Error ? error.message : "Submission failed"),
        ]);
      }
    });
    await Promise.all(requests);
    setIsSubmitting(false);
  };

  return (
    <div className="grid gap-4" data-testid="backtest-studio">
      <section className="relative overflow-hidden rounded-2xl border border-a/20 bg-gradient-to-br from-a/10 via-s1 to-c/5 p-5">
        <div className="pointer-events-none absolute -right-12 -top-20 size-64 rounded-full border border-a/10" />
        <div className="relative flex flex-wrap items-start justify-between gap-4">
          <div className="max-w-3xl">
            <div className="mb-2 flex items-center gap-2 text-[10px] font-semibold tracking-[.18em] text-a uppercase">
              <FlaskConical size={14} /> Research workbench / 01
            </div>
            <h2 className="m-0 text-2xl font-semibold tracking-tight">Backtest Studio</h2>
            <p className="mt-2 mb-0 text-sm leading-relaxed text-tx2">
              Run independent strategy simulations against the same historical window. Compare performance,
              drawdown and consistency before a strategy enters validation.
            </p>
          </div>
          <div className="rounded-xl border border-line bg-s1/70 px-4 py-3">
            <div className="text-[10px] text-tx3">Execution model</div>
            <div className="mt-1 flex items-center gap-2 text-sm font-semibold">
              <Layers3 size={15} className="text-a" /> Parallel simulations
            </div>
            <div className="mt-1 text-[10px] text-tx3">Up to 4 independent background jobs</div>
          </div>
        </div>
        <div className="mt-5 grid grid-cols-2 gap-2 sm:grid-cols-4">
          <Metric label="Selected" value={String(selected.length)} note="strategies" />
          <Metric label="Completed" value={String(completed)} note="runs" />
          <Metric
            label="Running"
            value={String(
              running + (isSubmitting ? selected.length - submitted.length - submissionErrors.length : 0),
            )}
            note="background jobs"
          />
          <Metric label="Failed" value={String(failed + submissionErrors.length)} note="runs / submissions" />
        </div>
      </section>

      <div className="flex flex-wrap gap-2 border-b border-line">
        {(["overview", "results"] as const).map((t) => (
          <button
            key={t}
            type="button"
            onClick={() => {
              setTab(t);
            }}
            className={`border-b-2 px-3 py-2 text-xs ${tab === t ? "border-a text-a" : "border-transparent text-tx3"}`}
          >
            {t === "overview" ? "Configure batch" : "Comparison & results"}
          </button>
        ))}
      </div>

      {tab === "overview" ? (
        <div className="grid gap-4 xl:grid-cols-[minmax(0,1.1fr)_minmax(300px,.9fr)]">
          <Panel title="Strategy selection" badge={<span className="tag">{available.length} available</span>}>
            {screens.isPending ? (
              <Loading />
            ) : unavailable ? (
              <p role="status">
                Backtest execution is disabled in this deployment. You can review assumptions here. No
                simulations will be submitted.
              </p>
            ) : screens.isError ? (
              <ErrorState error={screens.error} onRetry={() => void screens.refetch()} />
            ) : (
              <div className="grid gap-2 p-4">
                <p className="m-0 text-xs text-tx3">
                  Select up to four registered screens. Each becomes an independent background job and streams
                  its own progress.
                </p>
                {available.map((s) => (
                  <button
                    key={s.name}
                    type="button"
                    onClick={() => {
                      toggle(s.name);
                    }}
                    className={`flex items-start gap-3 rounded-xl border p-3 text-left transition ${selected.includes(s.name) ? "border-a/50 bg-a/10" : "border-line bg-s2/30 hover:border-line2"}`}
                  >
                    <span
                      className={`mt-0.5 grid size-5 place-items-center rounded-md border ${selected.includes(s.name) ? "border-a bg-a text-white" : "border-line2"}`}
                    >
                      {selected.includes(s.name) && <CheckCircle2 size={13} />}
                    </span>
                    <span className="min-w-0 flex-1">
                      <span className="block text-sm font-semibold">{s.name}</span>
                      <span className="mt-1 block text-xs leading-relaxed text-tx3">{s.description}</span>
                      <span className="mt-2 block text-[10px] text-tx3">Lookback: {s.lookback} sessions</span>
                    </span>
                  </button>
                ))}
                {available.length === 0 && (
                  <p className="text-xs text-tx3">No registered screens returned by the backend.</p>
                )}
              </div>
            )}
          </Panel>
          <Panel title="Simulation protocol" badge={<span className="tag tag-g">Shared assumptions</span>}>
            <div className="grid grid-cols-2 gap-3 p-4">
              {owner && current && (
                <button
                  type="button"
                  className="col-span-2 rounded-lg border border-line p-2 text-sm text-tx"
                  onClick={() => {
                    const p = current.settings;
                    setDraft({
                      ...draft,
                      initialCapital: p.initialCapital,
                      maxPositionPct: p.maxPositionPct,
                      slippageBps: p.slippageBps,
                      atrMultiple: p.atrTenths / 10,
                      riskPct: p.riskBps / 100,
                      maxPositions: p.maxPositions,
                      maxHold: p.maxHold,
                      regime: p.regime,
                      costs: p.costs,
                    });
                  }}
                >
                  Apply workspace preset v{current.revision} · {current.settings.maxPositions} positions ·{" "}
                  {current.settings.riskBps / 100}% risk
                </button>
              )}
              {owner && preset.isError && (
                <p className="col-span-2 text-xs text-tx3">
                  Workspace preset unavailable. Review the inputs before running.
                </p>
              )}
              <Field label="Start date">
                <input
                  type="date"
                  value={draft.from}
                  onChange={(e) => {
                    setDraft({ ...draft, from: e.target.value });
                  }}
                />
              </Field>
              <Field label="End date">
                <input
                  type="date"
                  value={draft.to || latestSession || ""}
                  onChange={(e) => {
                    setDraft({ ...draft, to: e.target.value });
                  }}
                />
                <span className="text-[10px]">
                  {latestSession
                    ? "Latest session · " + latestSession
                    : dateProbe.isFetching
                      ? "Checking available dates…"
                      : "No session date available"}
                </span>
              </Field>

              <Field label="Starting capital (₹)">
                <input
                  type="number"
                  min="1"
                  max="1000000000"
                  required
                  value={Number.isNaN(draft.initialCapital) ? "" : draft.initialCapital}
                  onChange={(e) => {
                    setDraft({ ...draft, initialCapital: e.target.valueAsNumber });
                  }}
                />
              </Field>
              <Field label="Position cap (%)">
                <input
                  type="number"
                  min="1"
                  max="100"
                  required
                  value={Number.isNaN(draft.maxPositionPct) ? "" : draft.maxPositionPct}
                  onChange={(e) => {
                    setDraft({ ...draft, maxPositionPct: e.target.valueAsNumber });
                  }}
                />
              </Field>
              <Field label="Slippage (basis points)">
                <input
                  type="number"
                  min="0"
                  max="1000"
                  required
                  value={Number.isNaN(draft.slippageBps) ? "" : draft.slippageBps}
                  onChange={(e) => {
                    setDraft({ ...draft, slippageBps: e.target.valueAsNumber });
                  }}
                />
              </Field>
              {reversed && (
                <p role="alert" className="col-span-2 text-dn">
                  Start date must be on or before the end date.
                </p>
              )}
              {!assumptionsValid && (
                <p role="alert" className="col-span-2 text-xs text-warn">
                  Use whole numbers. Enter capital between 1 and 1 billion, a cap of 1–100% and slippage of
                  0–1,000 basis points.
                </p>
              )}
              <Field label="Stop · ATR(14)">
                <select
                  value={draft.atrMultiple}
                  onChange={(e) => {
                    setDraft({ ...draft, atrMultiple: Number(e.target.value) });
                  }}
                >
                  {![1.5, 2, 2.5, 3].includes(draft.atrMultiple) && (
                    <option value={draft.atrMultiple}>{draft.atrMultiple}×</option>
                  )}
                  <option value={1.5}>1.5×</option>
                  <option value={2}>2×</option>
                  <option value={2.5}>2.5×</option>
                  <option value={3}>3×</option>
                </select>
              </Field>
              <Field label="Max holding">
                <select
                  value={draft.maxHold}
                  onChange={(e) => {
                    setDraft({ ...draft, maxHold: Number(e.target.value) });
                  }}
                >
                  {![5, 10, 15, 20].includes(draft.maxHold) && (
                    <option value={draft.maxHold}>{draft.maxHold} sessions</option>
                  )}
                  <option value={5}>5 sessions</option>
                  <option value={10}>10 sessions</option>
                  <option value={15}>15 sessions</option>
                  <option value={20}>20 sessions</option>
                </select>
              </Field>
              <Field label="Risk per trade">
                <select
                  value={draft.riskPct}
                  onChange={(e) => {
                    setDraft({ ...draft, riskPct: Number(e.target.value) });
                  }}
                >
                  {![0.5, 1, 2].includes(draft.riskPct) && (
                    <option value={draft.riskPct}>{draft.riskPct}%</option>
                  )}
                  <option value={0.5}>0.5%</option>
                  <option value={1}>1%</option>
                  <option value={2}>2%</option>
                </select>
              </Field>
              <Field label="Concurrent positions">
                <select
                  value={draft.maxPositions}
                  onChange={(e) => {
                    setDraft({ ...draft, maxPositions: Number(e.target.value) });
                  }}
                >
                  {![3, 5, 10].includes(draft.maxPositions) && (
                    <option value={draft.maxPositions}>{draft.maxPositions}</option>
                  )}
                  <option value={3}>3</option>
                  <option value={5}>5</option>
                  <option value={10}>10</option>
                </select>
              </Field>
              <label className="col-span-2 flex items-center gap-2 text-xs text-tx2">
                <input
                  type="checkbox"
                  checked={draft.costs}
                  onChange={(e) => {
                    setDraft({ ...draft, costs: e.target.checked });
                  }}
                />{" "}
                Include charges and slippage
              </label>
              <label className="col-span-2 flex items-center gap-2 text-xs text-tx2">
                <input
                  type="checkbox"
                  checked={draft.regime}
                  onChange={(e) => {
                    setDraft({ ...draft, regime: e.target.checked });
                  }}
                />{" "}
                Apply Nifty 50 regime filter
              </label>
              <div className="col-span-2 rounded-lg border border-line bg-s2/30 p-3 text-[11px] leading-relaxed text-tx3">
                <ShieldCheck size={13} className="mr-1 inline text-a" /> Identical assumptions are applied to
                every selected strategy. Simulations are research-only; no orders or paper positions are
                created.
              </div>
              <button
                type="button"
                disabled={
                  unavailable ||
                  reversed ||
                  selected.length === 0 ||
                  !assumptionsValid ||
                  !draft.from ||
                  !toDateReady(draft.to, latestSession) ||
                  isSubmitting
                }
                onClick={() => void run()}
                className="btn btn-pri col-span-2 justify-center"
              >
                <Play size={14} />{" "}
                {unavailable
                  ? "Execution disabled"
                  : selected.length === 0
                    ? "Select a strategy to run"
                    : isSubmitting
                      ? "Submitting jobs…"
                      : `Run ${selected.length} ${selected.length === 1 ? "strategy" : "strategies"} in parallel`}
              </button>
            </div>
          </Panel>
        </div>
      ) : (
        <div className="grid gap-4">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div>
              <h3 className="m-0 text-base font-semibold">Batch comparison</h3>
              <p className="m-0 mt-1 text-xs text-tx3">Independent simulations · results for this session</p>
            </div>
            <button
              type="button"
              className="btn"
              onClick={() => {
                setTab("overview");
              }}
            >
              Edit batch
            </button>
          </div>
          {isSubmitting && (
            <div role="status" className="rounded-lg border border-a/30 bg-a/5 p-3 text-xs text-tx2">
              Submitting independent jobs…
            </div>
          )}
          {submissionErrors.map((error) => (
            <div
              key={error}
              role="alert"
              className="rounded-lg border border-dn/30 bg-dn/5 p-3 text-xs text-dn"
            >
              {error}
            </div>
          ))}
          {submitted.length === 0 && !isSubmitting ? (
            <div className="rounded-xl border border-dashed border-line2 p-8 text-center text-sm text-tx3">
              {unavailable
                ? "No batch results in this session. Execution is disabled in this deployment."
                : "Configure a batch and start simulations to see their live progress and results here."}
            </div>
          ) : null}
          {submitted.map((job) => (
            <BacktestJobCard
              key={job.id}
              id={job.id}
              screen={job.screen}
              dateRange={job.from + " → " + job.to}
              onStatus={onStatus}
            />
          ))}
        </div>
      )}
    </div>
  );
}

function toDateReady(explicit: string, latest: string | undefined) {
  return Boolean(explicit || latest);
}
function Metric({ label, value, note }: { label: string; value: string; note: string }) {
  return (
    <div className="rounded-xl border border-line bg-s1/60 p-3">
      <div className="text-[10px] text-tx3">{label}</div>
      <div className="mt-1 text-xl font-semibold num">{value}</div>
      <div className="text-[10px] text-tx3">{note}</div>
    </div>
  );
}
function Field({ label, children }: { label: string; children: ReactNode }) {
  return (
    <label className="grid gap-1 text-[11px] text-tx3">
      {label}
      {children}
    </label>
  );
}

function loadSavedJobs(): SubmittedJob[] {
  try {
    const raw: unknown = JSON.parse(localStorage.getItem("auratrade:backtest-studio:jobs") ?? "[]");
    if (!Array.isArray(raw)) return [];
    return raw.filter((item: unknown): item is SubmittedJob => {
      if (typeof item !== "object" || item === null) return false;
      const candidate = item as Record<string, unknown>;
      return (
        typeof candidate.id === "string" &&
        typeof candidate.screen === "string" &&
        typeof candidate.from === "string" &&
        typeof candidate.to === "string"
      );
    });
  } catch {
    return [];
  }
}
