import clsx from "clsx";
import { LockKeyhole, RefreshCw, Rocket, ShieldCheck } from "lucide-react";
import { useState } from "react";
import { GateView, type ExecutionJob, type StrategyLifecycle } from "@/api/schemas";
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
  onDeploy: (lifecycleId: string, deployedBy: string, note: string) => void;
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
  const parsed = GateView.safeParse(job?.result ?? null);
  const report = parsed.success ? parsed.data : null;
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
                Review the report above. Approval records this immutable validated version; it does
                not place orders.
              </p>
              <label className="grid gap-1 text-[11px] text-tx3">
                Approved by
                <input
                  value={actor}
                  onChange={(e) => setActor(e.target.value)}
                  className="rounded-lg border border-line2 bg-s2 px-3 py-2 text-xs text-tx"
                  placeholder="Your name / reviewer ID"
                />
              </label>
              <label className="grid gap-1 text-[11px] text-tx3">
                Approval rationale
                <textarea
                  value={decisionNote}
                  onChange={(e) => setDecisionNote(e.target.value)}
                  className="rounded-lg border border-line2 bg-s2 px-3 py-2 text-xs text-tx"
                  rows={2}
                  placeholder="Why is this version approved?"
                />
              </label>
              <button
                type="button"
                disabled={approving || !actor.trim() || !decisionNote.trim()}
                onClick={() => onApprove(actor.trim(), decisionNote.trim())}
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
                    Register this approved version for paper-trading monitoring. This does not
                    connect a broker or submit orders.
                  </p>
                  <label className="grid gap-1 text-[11px] text-tx3">
                    Deployed by
                    <input
                      value={actor}
                      onChange={(e) => setActor(e.target.value)}
                      className="rounded-lg border border-line2 bg-s2 px-3 py-2 text-xs text-tx"
                      placeholder="Your name / reviewer ID"
                    />
                  </label>
                  <label className="grid gap-1 text-[11px] text-tx3">
                    Deployment note
                    <textarea
                      value={decisionNote}
                      onChange={(e) => setDecisionNote(e.target.value)}
                      className="rounded-lg border border-line2 bg-s2 px-3 py-2 text-xs text-tx"
                      rows={2}
                      placeholder="Paper deployment rationale"
                    />
                  </label>
                  <button
                    type="button"
                    disabled={deploying || !actor.trim() || !decisionNote.trim()}
                    onClick={() => onDeploy(item.id, actor.trim(), decisionNote.trim())}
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
              <div className="text-[11px] text-tx3">Approved by {item.approvedBy} · {new Date(item.approvedAt).toLocaleString()}</div>
              <p className="m-0 text-xs text-tx2">{item.approvalNote}</p>
              {item.status === "APPROVED" && (
                <div className="grid gap-2 border-t border-line pt-2">
                  <p className="m-0 text-[11px] text-tx3">Register this approved version for paper-trading monitoring. This does not connect a broker or submit orders.</p>
                  <label className="grid gap-1 text-[11px] text-tx3">Deployed by
                    <input value={actor} onChange={e => setActor(e.target.value)} className="rounded-lg border border-line2 bg-s2 px-3 py-2 text-xs text-tx" placeholder="Your name / reviewer ID" />
                  </label>
                  <label className="grid gap-1 text-[11px] text-tx3">Deployment note
                    <textarea value={decisionNote} onChange={e => setDecisionNote(e.target.value)} className="rounded-lg border border-line2 bg-s2 px-3 py-2 text-xs text-tx" rows={2} placeholder="Paper deployment rationale" />
                  </label>
                  <button type="button" disabled={deploying || !actor.trim() || !decisionNote.trim()} onClick={() => onDeploy(item.id, actor.trim(), decisionNote.trim())} className="btn btn-pri inline-flex items-center justify-center gap-2">
                    <Rocket size={14} /> {deploying ? "Registering…" : "Register for paper trading"}
                  </button>
                </div>
              )}
              {item.status === "PAPER_TRADING" && <div className="text-xs text-up">Registered for paper trading. Strategy execution/monitoring adapter is a separate integration step.</div>}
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

function MiniStat({ label, value }: { label: string; value: string }) {
  return (
    <div className="rounded-lg border border-line bg-s2/40 p-2">
      <div className="text-[10px] text-tx3">{label}</div>
      <div className="num mt-1 text-sm font-semibold text-tx">{value}</div>
    </div>
  );
}
