import clsx from "clsx";
import { ChevronDown, ChevronRight, LockKeyhole, RefreshCw, Rocket, ShieldCheck } from "lucide-react";
import { useState } from "react";
import { type ExecutionJob, type StrategyLifecycle } from "@/api/schemas";
import { parseGateReport } from "./strategy-validation-report";
import { ExecutionStageRibbon, type ExecutionStage } from "@/components/jobs/ExecutionStageRibbon";

type Props = {
  strategyName: string;
  job: ExecutionJob | null;
  jobRunning: boolean;
  connection: "idle" | "connecting" | "connected" | "reconnecting";
  error: string | null;
  submitting: boolean;
  cancelling: boolean;
  onRun: () => void;
  onCancel: () => void;
  lifecycle: StrategyLifecycle[];
  approving: boolean;
  deploying: boolean;
  onApprove: (approvedBy: string, note: string) => void;
  onDeploy: (lifecycleId: string, paperAccountId: number, deployedBy: string, note: string) => void;
};

export function StrategyValidationJob({
  strategyName,
  job,
  jobRunning,
  connection,
  error,
  submitting,
  cancelling,
  onRun,
  onCancel,
  lifecycle,
  approving,
  deploying,
  onApprove,
  onDeploy,
}: Props) {
  const [actor, setActor] = useState("");
  const [decisionNote, setDecisionNote] = useState("");
  const [paperAccountId, setPaperAccountId] = useState("");
  const [failureIntelligenceExpanded, setFailureIntelligenceExpanded] = useState(true);
  const report = parseGateReport(job?.result ?? null);
  const hasResult = job?.result !== null && job?.result !== undefined;
  const stages: ExecutionStage[] = (job?.stages ?? []).map((stage) => ({
    id: stage.id,
    label: stage.name,
    status: stage.status,
    progress: stage.total > 0 ? (stage.completed / stage.total) * 100 : undefined,
    detail: stage.message ?? undefined,
    duration:
      stage.startedAt && stage.finishedAt
        ? `${Math.max(
            0,
            Math.round((Date.parse(stage.finishedAt) - Date.parse(stage.startedAt)) / 1000),
          )} sec`
        : undefined,
  }));
  const currentStage = job?.stages.find((stage) => stage.id === job.currentStageId);

  return (
    <div className="grid gap-3">
      <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-line bg-s2/30 p-3">
        <div>
          <div className="text-xs font-semibold text-tx">Pre-registered strategy gate</div>
          <div className="mt-0.5 text-[11px] text-tx3">
            Out-of-sample, walk-forward and risk checks · background execution
          </div>
        </div>
        <div className="flex items-center gap-2">
          {jobRunning && (
            <button type="button" onClick={onCancel} disabled={cancelling} className="btn btn-sec">
              {cancelling ? "Cancelling…" : "Cancel run"}
            </button>
          )}
          <button
            type="button"
            onClick={onRun}
            disabled={jobRunning || submitting}
            className="btn btn-pri inline-flex items-center gap-2"
          >
            <RefreshCw size={14} className={jobRunning || submitting ? "animate-spin" : ""} />
            {submitting ? "Submitting…" : jobRunning ? "Validation running…" : "Run validation"}
          </button>
        </div>
      </div>

      {stages.length > 0 && <ExecutionStageRibbon stages={stages} label="Strategy validation stages" />}
      {jobRunning && (
        <div className="flex flex-wrap items-center justify-between gap-2 text-[11px] text-tx3">
          <span>
            {currentStage?.name ?? job?.message ?? "Queued"}
            {currentStage?.message ? " · " + currentStage.message : ""}
          </span>
          <span>
            {connection === "connected"
              ? "Live updates connected"
              : connection === "reconnecting"
                ? "Reconnecting to live updates…"
                : "Connecting to live updates…"}
          </span>
        </div>
      )}
      {jobRunning && job && job.progressTotal > 0 && (
        <div className="h-1.5 overflow-hidden rounded-full bg-line">
          <div
            className="h-full rounded-full bg-a transition-all"
            style={{
              width: `${Math.min(100, (job.progressCompleted / job.progressTotal) * 100)}%`,
            }}
          />
        </div>
      )}
      {error && (
        <div role="alert" className="rounded-lg border border-dn/30 bg-dn/5 p-3 text-xs text-dn">
          {error}
        </div>
      )}
      {job?.status === "FAILED" && (
        <div className="text-xs text-dn">Validation failed. Review the error before retrying.</div>
      )}
      {job?.status === "CANCELLED" && <div className="text-xs text-tx3">Validation was cancelled.</div>}
      {!report && !job && !jobRunning && (
        <div
          className="grid gap-2 rounded-xl border border-dashed border-line2 bg-s2/20 p-4"
          data-testid="failure-intelligence-empty"
        >
          <div className="flex items-center gap-2 text-sm font-semibold text-tx">
            <ShieldCheck size={16} className="text-a" />
            Failure Intelligence
          </div>
          <p className="m-0 max-w-2xl text-xs leading-relaxed text-tx3">
            Entry-condition diagnostics will appear here after a validation run completes. AuraTrade will
            compare signal-time conditions with closed out-of-sample trade outcomes; it will not infer causes
            from losses alone.
          </p>
          <div className="text-[11px] text-tx2">
            Run validation to populate signal cohorts, exit analysis and best/worst trade evidence.
          </div>
        </div>
      )}
      {job?.status === "COMPLETED" && !report && (
        <div className="grid gap-2 rounded-xl border border-warn/30 bg-warn/5 p-3">
          <div className="text-xs font-semibold text-warn">
            Validation completed, but the report could not be interpreted
          </div>
          <p className="m-0 text-[11px] leading-relaxed text-tx2">
            The job finished successfully, but its result does not match the expected validation report
            contract. The payload is shown below instead of silently hiding it. Approval remains locked until
            the report can be verified.
          </p>
          {job.message && <p className="m-0 text-[11px] text-tx3">Job message: {job.message}</p>}
          {hasResult ? (
            <details className="rounded-lg border border-line bg-s1 p-2">
              <summary className="cursor-pointer text-[11px] font-medium text-tx2">
                Inspect raw validation result
              </summary>
              <pre className="mt-2 max-h-96 overflow-auto whitespace-pre-wrap break-words text-[10px] text-tx3">
                {formatResult(job.result)}
              </pre>
            </details>
          ) : (
            <p className="m-0 text-[11px] text-dn">
              The backend returned no result payload for this completed job.
            </p>
          )}
        </div>
      )}

      {report && (
        <div className="grid gap-3">
          <div className="flex flex-wrap items-center gap-2">
            <span className={clsx("tag", report.passed ? "tag-g" : "tag-r")}>
              {report.passed ? "Gate passed" : "Not approved"}
            </span>
            <span className="text-[11px] text-tx3">
              As of {report.to} · {report.source} · {report.seconds.toFixed(0)} sec
            </span>
          </div>
          <div className="grid grid-cols-2 gap-2 sm:grid-cols-4">
            <MiniStat label="OOS trades" value={String(report.outOfSample.trades)} />
            <MiniStat label="Win rate" value={(report.outOfSample.winRate * 100).toFixed(1) + "%"} />
            <MiniStat label="Expectancy" value={report.outOfSample.expectancy.toFixed(2)} />
            <MiniStat label="Profit factor" value={report.outOfSample.profitFactor?.toFixed(2) ?? "—"} />
          </div>
          {report.diagnostics ? (
            <section className="overflow-hidden rounded-xl border border-line bg-s2/20">
              <button
                type="button"
                aria-expanded={failureIntelligenceExpanded}
                aria-controls="failure-intelligence-content"
                onClick={() => {
                  setFailureIntelligenceExpanded((expanded) => !expanded);
                }}
                className="flex w-full flex-wrap items-center justify-between gap-2 p-3 text-left transition-colors hover:bg-s2/50"
              >
                <span className="flex min-w-0 items-center gap-2">
                  {failureIntelligenceExpanded ? (
                    <ChevronDown size={16} className="shrink-0 text-tx3" />
                  ) : (
                    <ChevronRight size={16} className="shrink-0 text-tx3" />
                  )}
                  <span className="min-w-0">
                    <span className="block text-sm font-semibold text-tx">Failure Intelligence</span>
                    <span className="block text-[11px] text-tx3">
                      Selected strategy · selected setting · out-of-sample closed trades only
                    </span>
                  </span>
                </span>
                <span className="flex items-center gap-2">
                  <span className="tag">{report.diagnostics.trades} trades analysed</span>
                  <span className="text-[11px] font-medium text-a">
                    {failureIntelligenceExpanded ? "Collapse" : "Expand"}
                  </span>
                </span>
              </button>
              {failureIntelligenceExpanded && (
                <div id="failure-intelligence-content" className="grid gap-3 border-t border-line p-3">
                  <div className="grid grid-cols-2 gap-2 sm:grid-cols-4">
                    <MiniStat label="Net P&L" value={money(report.diagnostics.totalNet)} />
                    <MiniStat label="Expectancy / trade" value={money(report.diagnostics.expectancy)} />
                    <MiniStat label="Profit factor" value={report.diagnostics.profitFactor.toFixed(2)} />
                    <MiniStat
                      label="Top 5 winner share"
                      value={report.diagnostics.topFiveWinnerSharePct.toFixed(1) + "%"}
                    />
                  </div>
                  <div className="grid gap-3 md:grid-cols-2">
                    <CohortTable title="Exit reason" rows={report.diagnostics.byExitReason} />
                    <CohortTable title="Holding period" rows={report.diagnostics.byHoldingPeriod} />
                    <CohortTable title="Invalidation rule" rows={report.diagnostics.byInvalidationRule} />
                  </div>
                  <div className="grid gap-3 md:grid-cols-2">
                    <CohortTable title="RSI at signal" rows={report.diagnostics.byRsiAtSignal} />
                    <CohortTable
                      title="Volume ratio at signal"
                      rows={report.diagnostics.byVolumeRatioAtSignal}
                    />
                    <CohortTable
                      title="Entry extension vs 20DMA"
                      rows={report.diagnostics.byBreakoutExtensionAtSignal}
                    />
                    <CohortTable
                      title="Market regime at signal"
                      rows={report.diagnostics.byMarketRegimeAtSignal}
                    />
                  </div>
                  <div className="grid gap-2 rounded-lg border border-line bg-s2/30 p-3">
                    <div className="text-xs font-semibold text-tx">Signal-time context coverage</div>
                    <div className="grid gap-2 sm:grid-cols-2">
                      <div>
                        <div className="text-[10px] font-medium text-tx2">
                          Available in this historical run
                        </div>
                        <div className="mt-1 text-[11px] text-tx3">
                          OHLCV momentum, RSI, volume ratio, ATR, moving-average extension, 52-week-high
                          distance, NIFTY 20-session return, relative strength and NIFTY SMA200 regime
                        </div>
                      </div>
                      <div>
                        <div className="text-[10px] font-medium text-tx2">Not captured in this run</div>
                        <div className="mt-1 text-[11px] text-tx3">
                          Sector breadth/rotation, FII/DII and promoter disclosures, point-in-time
                          fundamentals, company news and regulatory events. These are shown as unavailable,
                          not treated as zero.
                        </div>
                      </div>
                    </div>
                  </div>
                  <div className="grid gap-2">
                    <div>
                      <div className="text-xs font-semibold text-tx">Exit-policy counterfactuals</div>
                      <p className="m-0 mt-1 text-[10px] text-tx3">
                        The portfolio replay starts every policy with equal OOS capital, but quantities and
                        admitted entries can differ as cash, equity and slots change. The matched comparison
                        below uses only trades admitted by the original OOS portfolio, with identical entry
                        dates and quantities; counterfactual open positions are marked at the OOS end. This
                        matched cohort excludes baseline positions that were still open at the OOS end. These
                        are exploratory diagnostics, not approved settings; do not select a policy from these
                        OOS results.
                      </p>
                    </div>
                    <div className="overflow-x-auto rounded-lg border border-line">
                      <table className="w-full min-w-[1120px] text-[11px]">
                        <thead className="bg-s2/50 text-left text-tx3">
                          <tr>
                            <th className="p-2 font-normal">Exit policy</th>
                            <th className="p-2 text-right font-normal">Signals</th>
                            <th className="p-2 text-right font-normal">Trades</th>
                            <th className="p-2 text-right font-normal">Expectancy</th>
                            <th className="p-2 text-right font-normal">PF</th>
                            <th className="p-2 text-right font-normal">Max DD</th>
                            <th className="p-2 text-right font-normal">OOS start equity</th>
                            <th className="p-2 text-right font-normal">Final equity</th>
                            <th className="p-2 text-right font-normal">Avg positions</th>
                            <th className="p-2 text-right font-normal">Peak / limit</th>
                            <th className="p-2 text-right font-normal">Open at end</th>
                            <th className="p-2 text-right font-normal">Matched N</th>
                            <th className="p-2 text-right font-normal">Matched closed / open</th>
                            <th className="p-2 text-right font-normal">Matched net</th>
                            <th className="p-2 text-right font-normal">Matched expectancy</th>
                            <th className="p-2 text-right font-normal">Matched PF</th>
                          </tr>
                        </thead>
                        <tbody>
                          {report.diagnostics.exitPolicyCounterfactuals.map((row) => (
                            <tr key={row.policy} className="border-t border-line">
                              <td className="p-2">
                                <div className="font-medium text-tx">{row.policy.replaceAll("_", " ")}</div>
                                <div className="max-w-[280px] text-[10px] text-tx3">{row.description}</div>
                              </td>
                              <td className="num p-2 text-right">{row.eligibleSignals}</td>
                              <td className="num p-2 text-right">{row.closedTrades}</td>
                              <td
                                className={clsx(
                                  "num p-2 text-right",
                                  row.expectancy < 0 ? "text-dn" : "text-up",
                                )}
                              >
                                {money(row.expectancy)}
                              </td>
                              <td className="num p-2 text-right">
                                {row.profitFactor > 0 ? row.profitFactor.toFixed(2) : "—"}
                              </td>
                              <td className="num p-2 text-right">{row.maxDrawdownPct.toFixed(1)}%</td>
                              <td className="num p-2 text-right">{money(row.oosStartEquity)}</td>
                              <td className="num p-2 text-right">{money(row.finalEquity)}</td>
                              <td className="num p-2 text-right">{row.averageOpenPositions.toFixed(2)}</td>
                              <td
                                className={clsx(
                                  "num p-2 text-right",
                                  row.positionLimit !== undefined && row.maxOpenPositions > row.positionLimit
                                    ? "text-dn"
                                    : "text-tx2",
                                )}
                              >
                                {row.maxOpenPositions} / {row.positionLimit ?? "—"}
                              </td>
                              <td className="num p-2 text-right">{row.openAtEnd}</td>
                              <td className="num p-2 text-right">{row.matchedTrades ?? "—"}</td>
                              <td className="num p-2 text-right">
                                {row.matchedClosedTrades ?? "—"} / {row.matchedOpenAtEnd ?? "—"}
                              </td>
                              <td
                                className={clsx(
                                  "num p-2 text-right",
                                  row.matchedTotalNet == null
                                    ? "text-tx3"
                                    : row.matchedTotalNet < 0
                                      ? "text-dn"
                                      : "text-up",
                                )}
                              >
                                {row.matchedTotalNet == null ? "—" : money(row.matchedTotalNet)}
                              </td>
                              <td
                                className={clsx(
                                  "num p-2 text-right",
                                  row.matchedExpectancy == null
                                    ? "text-tx3"
                                    : row.matchedExpectancy < 0
                                      ? "text-dn"
                                      : "text-up",
                                )}
                              >
                                {row.matchedExpectancy == null ? "—" : money(row.matchedExpectancy)}
                              </td>
                              <td className="num p-2 text-right">
                                {row.matchedProfitFactor == null || row.matchedProfitFactor <= 0
                                  ? "—"
                                  : row.matchedProfitFactor.toFixed(2)}
                              </td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  </div>
                  <div className="grid gap-3 md:grid-cols-2">
                    <TradeList title="Largest losses" rows={report.diagnostics.worstTrades} />
                    <TradeList title="Largest winners" rows={report.diagnostics.bestTrades} />
                  </div>
                  <TradeLedger rows={report.diagnostics.allTrades} />
                  {report.diagnostics.interpretationLimits.some((item) => item.trim().length > 0) && (
                    <details className="text-[11px] text-tx3">
                      <summary className="cursor-pointer">Interpretation limits</summary>
                      <ul className="mt-2 grid gap-1 pl-4">
                        {report.diagnostics.interpretationLimits
                          .filter((item) => item.trim().length > 0)
                          .map((item) => (
                            <li key={item}>{item}</li>
                          ))}
                      </ul>
                    </details>
                  )}
                </div>
              )}
            </section>
          ) : (
            <div
              className="grid gap-1 rounded-xl border border-dashed border-warn/30 bg-warn/5 p-3"
              data-testid="failure-intelligence-unavailable"
            >
              <div className="text-xs font-semibold text-tx">
                Failure Intelligence unavailable for this report
              </div>
              <p className="m-0 text-[11px] text-tx3">
                The validation result contains no diagnostics payload. Re-run validation after the backend
                diagnostics are available; approval evidence remains separate.
              </p>
            </div>
          )}
          <div className="overflow-x-auto">
            <table className="w-full text-xs">
              <thead className="text-left text-tx3">
                <tr>
                  <th className="py-1 font-normal">Validation check</th>
                  <th className="py-1 font-normal">Observed</th>
                  <th className="py-1 font-normal">Threshold</th>
                  <th className="py-1 font-normal">Result</th>
                </tr>
              </thead>
              <tbody>
                {report.checks.map((check) => (
                  <tr key={check.name} className="border-t border-line">
                    <td className="py-2 text-tx2">{check.name}</td>
                    <td className="num">{check.value}</td>
                    <td className="num">{check.threshold}</td>
                    <td>
                      {check.passed ? (
                        <span className="text-up">Pass</span>
                      ) : (
                        <span className="text-dn">Fail</span>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          {report.caveats.length > 0 && (
            <ul className="m-0 grid gap-1 pl-4 text-[11px] text-tx3">
              {report.caveats.map((c) => (
                <li key={c}>{c}</li>
              ))}
            </ul>
          )}
          <div className="flex items-center gap-2 rounded-lg border border-line p-3 text-xs">
            <LockKeyhole size={15} className="text-warn" />
            {report.passed
              ? "Eligible for a separate human approval review; not activated."
              : "Activation locked until all required checks pass and a human approves."}
          </div>
          {report.passed && job?.status === "COMPLETED" && lifecycle.length === 0 && (
            <div className="grid gap-2 rounded-xl border border-a/25 bg-a/5 p-3">
              <div className="flex items-center gap-2 text-xs font-semibold">
                <ShieldCheck size={15} /> Human approval decision
              </div>
              <p className="m-0 text-[11px] text-tx3">
                Review the report above. Approval records this immutable validated version; it does not place
                orders.
              </p>
              <label className="grid gap-1 text-[11px] text-tx3">
                Approved by
                <input
                  value={actor}
                  onChange={(e) => {
                    setActor(e.target.value);
                  }}
                  className="rounded-lg border border-line2 bg-s2 px-3 py-2 text-xs text-tx"
                  placeholder="Your name / reviewer ID"
                />
              </label>
              <label className="grid gap-1 text-[11px] text-tx3">
                Approval rationale
                <textarea
                  value={decisionNote}
                  onChange={(e) => {
                    setDecisionNote(e.target.value);
                  }}
                  className="rounded-lg border border-line2 bg-s2 px-3 py-2 text-xs text-tx"
                  rows={2}
                  placeholder="Why is this version approved?"
                />
              </label>
              <button
                type="button"
                disabled={approving || !actor.trim() || !decisionNote.trim()}
                onClick={() => {
                  onApprove(actor.trim(), decisionNote.trim());
                  setActor("");
                  setDecisionNote("");
                }}
                className="btn btn-pri inline-flex items-center justify-center gap-2"
              >
                <ShieldCheck size={14} />
                {approving ? "Recording approval…" : "Approve validated version"}
              </button>
            </div>
          )}
          {lifecycle.map((item) => (
            <div key={item.id} className="grid gap-2 rounded-xl border border-line bg-s2/30 p-3">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="text-xs font-semibold">{item.strategyRef}</div>
                <span className="tag">{item.status.replace("_", " ")}</span>
              </div>
              <div className="text-[11px] text-tx3">
                Approved by {item.approvedBy} · {new Date(item.approvedAt).toLocaleString()}
              </div>
              <p className="m-0 text-xs text-tx2">{item.approvalNote}</p>
              {item.status === "APPROVED" && (
                <div className="grid gap-2 border-t border-line pt-2">
                  <p className="m-0 text-[11px] text-tx3">
                    Register this approved version for paper-trading monitoring. This does not connect a
                    broker or submit orders.
                  </p>
                  <label className="grid gap-1 text-[11px] text-tx3">
                    Existing paper account ID
                    <input
                      inputMode="numeric"
                      value={paperAccountId}
                      onChange={(e) => {
                        setPaperAccountId(e.target.value.replace(/[^0-9]/g, ""));
                      }}
                      className="rounded-lg border border-line2 bg-s2 px-3 py-2 text-xs text-tx"
                      placeholder="Choose an existing account ID"
                    />
                  </label>
                  <label className="grid gap-1 text-[11px] text-tx3">
                    Deployed by
                    <input
                      value={actor}
                      onChange={(e) => {
                        setActor(e.target.value);
                      }}
                      className="rounded-lg border border-line2 bg-s2 px-3 py-2 text-xs text-tx"
                      placeholder="Your name / reviewer ID"
                    />
                  </label>
                  <label className="grid gap-1 text-[11px] text-tx3">
                    Deployment note
                    <textarea
                      value={decisionNote}
                      onChange={(e) => {
                        setDecisionNote(e.target.value);
                      }}
                      className="rounded-lg border border-line2 bg-s2 px-3 py-2 text-xs text-tx"
                      rows={2}
                      placeholder="Paper deployment rationale"
                    />
                  </label>
                  <button
                    type="button"
                    disabled={
                      deploying ||
                      !paperAccountId ||
                      Number(paperAccountId) <= 0 ||
                      !actor.trim() ||
                      !decisionNote.trim()
                    }
                    onClick={() => {
                      onDeploy(item.id, Number(paperAccountId), actor.trim(), decisionNote.trim());
                      setActor("");
                      setDecisionNote("");
                    }}
                    className="btn btn-pri inline-flex items-center justify-center gap-2"
                  >
                    <Rocket size={14} />
                    {deploying ? "Registering…" : "Register for paper trading"}
                  </button>
                </div>
              )}
              {item.status === "PAPER_TRADING" && (
                <div className="text-xs text-up">
                  Registered for paper trading. Strategy execution/monitoring adapter is a separate
                  integration step.
                </div>
              )}
            </div>
          ))}
        </div>
      )}
      {!job && !submitting && (
        <div className="rounded-xl border border-dashed border-line2 p-4 text-center text-xs text-tx3">
          No validation run loaded. Run the gate to see measured evidence for {strategyName}.
        </div>
      )}
    </div>
  );
}

function formatResult(value: unknown): string {
  try {
    return JSON.stringify(value, null, 2);
  } catch {
    return String(value);
  }
}

function MiniStat({ label, value }: { label: string; value: string }) {
  return (
    <div className="rounded-lg border border-line bg-s2/40 p-2">
      <div className="text-[10px] text-tx3">{label}</div>
      <div className="num mt-1 text-sm font-semibold text-tx">{value}</div>
    </div>
  );
}

function money(value: number): string {
  return new Intl.NumberFormat("en-IN", {
    style: "currency",
    currency: "INR",
    maximumFractionDigits: 0,
  }).format(value);
}

type CohortRow = {
  label: string;
  trades: number;
  winners: number;
  winRate: number;
  totalNet: number;
  expectancy: number;
};

function CohortTable({ title, rows }: { title: string; rows: CohortRow[] }) {
  return (
    <div className="min-w-0">
      <div className="mb-1 text-[11px] font-semibold text-tx2">{title}</div>
      <div className="overflow-x-auto">
        <table className="w-full text-[11px]">
          <thead className="text-left text-tx3">
            <tr>
              <th className="py-1 font-normal">Cohort</th>
              <th className="py-1 text-right font-normal">Trades</th>
              <th className="py-1 text-right font-normal">Win %</th>
              <th className="py-1 text-right font-normal">Net P&L</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((row) => (
              <tr key={row.label} className="border-t border-line">
                <td className="py-1.5 text-tx2">{row.label}</td>
                <td className="num text-right">{row.trades}</td>
                <td className="num text-right">{(row.winRate * 100).toFixed(1)}%</td>
                <td className={clsx("num text-right", row.totalNet < 0 ? "text-dn" : "text-up")}>
                  {money(row.totalNet)}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}

type TradeExample = {
  symbol: string;
  signalDate?: string;
  entryDate: string;
  entryPrice?: number | null;
  quantity?: number;
  exitDate: string;
  netPnl: number;
  outcome?: "PROFIT" | "LOSS" | "FLAT";
  assessment?: string;
  exitReason: string;
  sessionsHeld: number;
  maePct?: number | null;
  mfePct?: number | null;
  plannedStopPrice?: number | null;
  plannedRiskPerShare?: number | null;
  actualRiskPerShare?: number | null;
  stopDistancePct?: number | null;
  netRealizedR?: number | null;
  entryType?: string | null;
  entryTriggerPrice?: number | null;
  maxEntryPrice?: number | null;
  stopReason?: string | null;
  plannedRewardRisk?: number | null;
  signalFeatures?: {
    version: string;
    asOf: string;
    signalScore?: number | null;
    return20?: number | null;
    return60?: number | null;
    rsi14?: number | null;
    volumeRatio20?: number | null;
    atrPct14?: number | null;
    distanceFrom52wHigh?: number | null;
    priceVsSma20?: number | null;
    priceVsSma50?: number | null;
    benchmarkReturn20?: number | null;
    relativeStrength20?: number | null;
    marketRegime: string;
  } | null;
  invalidationRule?: string | null;
  invalidationObservedDate?: string | null;
  invalidationLevel?: number | null;
  invalidationClose?: number | null;
  finalExitPrice?: number | null;
  postExitReturns?: {
    sessions: number;
    date: string | null;
    close: number | null;
    returnPct: number | null;
    status: string;
  }[];
};

function TradeLedger({ rows }: { rows: TradeExample[] }) {
  return (
    <details className="rounded-lg border border-line">
      <summary className="flex cursor-pointer flex-wrap items-center justify-between gap-2 p-3 text-xs font-semibold text-tx">
        <span>Complete trade evidence ledger</span>
        <span className="tag">{rows.length} closed trades</span>
      </summary>
      <div className="overflow-x-auto border-t border-line">
        <table className="w-full min-w-[1480px] text-[10px]">
          <thead className="bg-s2/50 text-left text-tx3">
            <tr>
              {[
                "Symbol",
                "Signal date",
                "Entry date",
                "Entry type",
                "Entry",
                "Trigger / max",
                "Qty",
                "Stop",
                "Stop reason",
                "Stop distance",
                "Stop / ATR",
                "Planned R:R",
                "MAE",
                "MFE",
                "Net P&L",
                "Net R",
                "Exit",
                "Hold",
                "Score",
                "Return 20d",
                "Return 60d",
                "RSI",
                "Volume x",
                "ATR %",
                "20DMA extension",
                "50DMA extension",
                "52w high distance",
                "NIFTY 20d",
                "Relative strength",
                "NIFTY regime",
                "Post exit +5s / +10s / +15s",
              ].map((label) => (
                <th key={label} className="p-2 font-normal">
                  {label}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {rows.map((trade, index) => (
              <tr key={`${trade.symbol}-${trade.signalDate}-${index}`} className="border-t border-line">
                <td className="p-2 font-medium text-tx">{trade.symbol}</td>
                <td className="num p-2">{trade.signalDate ?? "—"}</td>
                <td className="num p-2">{trade.entryDate}</td>
                <td className="p-2">{trade.entryType ?? "—"}</td>
                <td className="num p-2">{trade.entryPrice?.toFixed(2) ?? "—"}</td>
                <td className="num p-2">
                  {trade.entryTriggerPrice != null && trade.maxEntryPrice != null
                    ? `${trade.entryTriggerPrice.toFixed(2)} / ${trade.maxEntryPrice.toFixed(2)}`
                    : "—"}
                </td>
                <td className="num p-2">{trade.quantity ?? "—"}</td>
                <td className="num p-2">{trade.plannedStopPrice?.toFixed(2) ?? "—"}</td>
                <td className="p-2">{trade.stopReason ?? "—"}</td>
                <td className="num p-2">
                  {trade.stopDistancePct != null ? `${trade.stopDistancePct.toFixed(2)}%` : "—"}
                </td>
                <td className="num p-2">
                  {trade.stopDistancePct != null &&
                  trade.signalFeatures?.atrPct14 != null &&
                  trade.signalFeatures.atrPct14 > 0
                    ? `${(trade.stopDistancePct / 100 / trade.signalFeatures.atrPct14).toFixed(2)}x`
                    : "—"}
                </td>
                <td className="num p-2">
                  {trade.plannedRewardRisk != null ? `${trade.plannedRewardRisk.toFixed(2)}R` : "—"}
                </td>
                <td className="num p-2 text-dn">
                  {trade.maePct != null ? `${trade.maePct.toFixed(2)}%` : "—"}
                </td>
                <td className="num p-2 text-up">
                  {trade.mfePct != null ? `${trade.mfePct.toFixed(2)}%` : "—"}
                </td>
                <td className={clsx("num p-2", trade.netPnl < 0 ? "text-dn" : "text-up")}>
                  {money(trade.netPnl)}
                </td>
                <td className="num p-2">
                  {trade.netRealizedR != null ? trade.netRealizedR.toFixed(2) : "—"}
                </td>
                <td className="p-2">
                  <details>
                    <summary className="cursor-pointer text-a">Why?</summary>
                    <p className="mt-1 min-w-[260px] whitespace-normal text-[10px] text-tx3">
                      {trade.assessment ?? "Assessment unavailable for this historical report."}
                    </p>
                  </details>
                  <span className="text-[10px] text-tx3">{trade.exitReason}</span>
                </td>
                <td className="num p-2">{trade.sessionsHeld}</td>
                <td className="num p-2">{trade.signalFeatures?.signalScore?.toFixed(1) ?? "—"}</td>
                <td className="num p-2">
                  {trade.signalFeatures?.return20 != null
                    ? `${(trade.signalFeatures.return20 * 100).toFixed(2)}%`
                    : "—"}
                </td>
                <td className="num p-2">
                  {trade.signalFeatures?.return60 != null
                    ? `${(trade.signalFeatures.return60 * 100).toFixed(2)}%`
                    : "—"}
                </td>
                <td className="num p-2">{trade.signalFeatures?.rsi14?.toFixed(1) ?? "—"}</td>
                <td className="num p-2">
                  {trade.signalFeatures?.volumeRatio20 != null
                    ? `${trade.signalFeatures.volumeRatio20.toFixed(2)}x`
                    : "—"}
                </td>
                <td className="num p-2">
                  {trade.signalFeatures?.atrPct14 != null
                    ? `${(trade.signalFeatures.atrPct14 * 100).toFixed(2)}%`
                    : "—"}
                </td>
                <td className="num p-2">
                  {trade.signalFeatures?.priceVsSma20 != null
                    ? `${(trade.signalFeatures.priceVsSma20 * 100).toFixed(2)}%`
                    : "—"}
                </td>
                <td className="num p-2">
                  {trade.signalFeatures?.priceVsSma50 != null
                    ? `${(trade.signalFeatures.priceVsSma50 * 100).toFixed(2)}%`
                    : "—"}
                </td>
                <td className="num p-2">
                  {trade.signalFeatures?.distanceFrom52wHigh != null
                    ? `${(trade.signalFeatures.distanceFrom52wHigh * 100).toFixed(2)}%`
                    : "—"}
                </td>
                <td className="num p-2">
                  {trade.signalFeatures?.benchmarkReturn20 != null
                    ? `${(trade.signalFeatures.benchmarkReturn20 * 100).toFixed(2)}%`
                    : "—"}
                </td>
                <td className="num p-2">
                  {trade.signalFeatures?.relativeStrength20 != null
                    ? `${(trade.signalFeatures.relativeStrength20 * 100).toFixed(2)}%`
                    : "—"}
                </td>
                <td className="p-2">{trade.signalFeatures?.marketRegime ?? "UNKNOWN"}</td>
                <td className="p-2">
                  {([5, 10, 15] as const).map((h) => {
                    const point = trade.postExitReturns?.find((item) => item.sessions === h);
                    return (
                      <span key={h} className="mr-2 whitespace-nowrap">
                        {h}s{" "}
                        {point?.status === "AVAILABLE" && point.returnPct != null
                          ? `${point.returnPct >= 0 ? "+" : ""}${point.returnPct.toFixed(1)}%`
                          : "n/a"}
                      </span>
                    );
                  })}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <p className="m-0 border-t border-line p-2 text-[10px] text-tx3">
        MAE/MFE include daily-bar highs/lows through the exit session; intraday ordering is unknown. Stop
        distance and net R are calculated from the actual slippage-adjusted entry fill. Missing signal
        features and post-exit bars are shown as unavailable.
      </p>
    </details>
  );
}

function TradeList({ title, rows }: { title: string; rows: TradeExample[] }) {
  return (
    <div className="min-w-0">
      <div className="mb-1 text-[11px] font-semibold text-tx2">{title}</div>
      <div className="grid gap-1">
        {rows.slice(0, 5).map((trade, index) => (
          <div
            key={`${trade.symbol}-${trade.entryDate}-${index}`}
            className="flex items-center justify-between gap-2 border-t border-line py-1.5 text-[11px]"
          >
            <div className="min-w-0">
              <div className="font-medium text-tx">
                {trade.symbol} <span className="font-normal text-tx3">· {trade.exitReason}</span>
              </div>
              <div className="text-tx3">
                {trade.entryDate} → {trade.exitDate} · {trade.sessionsHeld} sessions
                {trade.maePct != null && trade.mfePct != null
                  ? ` · MAE ${trade.maePct.toFixed(1)}% / MFE +${trade.mfePct.toFixed(1)}%`
                  : ""}
              </div>
              {trade.invalidationRule && (
                <div className="text-[10px] text-warn">
                  Invalidated {trade.invalidationObservedDate ?? "date unavailable"} ·{" "}
                  {trade.invalidationRule}
                  {trade.invalidationLevel != null && trade.invalidationClose != null
                    ? ` · close ${trade.invalidationClose.toFixed(2)} below level ${trade.invalidationLevel.toFixed(2)}`
                    : ""}
                </div>
              )}
              {trade.postExitReturns && trade.postExitReturns.length > 0 && (
                <div className="mt-1 flex flex-wrap gap-x-2 text-[10px] text-tx3">
                  {trade.postExitReturns.map((point) => (
                    <span key={point.sessions}>
                      +{point.sessions}s:{" "}
                      {point.status === "AVAILABLE" && point.returnPct != null
                        ? `${point.returnPct >= 0 ? "+" : ""}${point.returnPct.toFixed(1)}%`
                        : "n/a"}
                    </span>
                  ))}
                </div>
              )}
            </div>
            <div className={clsx("num shrink-0", trade.netPnl < 0 ? "text-dn" : "text-up")}>
              {money(trade.netPnl)}
            </div>
          </div>
        ))}
      </div>
    </div>
  );
}
