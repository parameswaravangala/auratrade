import { useStrategyLifecycle } from "@/api/queries";
import { parseGateReport } from "./strategy-validation-report";
import { useExecutionJobStream } from "@/platform/jobs/useExecutionJobStream";

type Props = {
  strategyId: string;
  strategyName: string;
  jobId: string | null;
  selected: boolean;
  onSelect: () => void;
};

/**
 * Compact cross-strategy status card; detailed gate evidence and decisions remain in the
 * selected workspace.
 */
export function StrategyValidationOverviewCard({
  strategyId,
  strategyName,
  jobId,
  selected,
  onSelect,
}: Props) {
  const stream = useExecutionJobStream(jobId);
  const lifecycle = useStrategyLifecycle(strategyId);
  const job = stream.job;
  const running = !!jobId && (!job || job.status === "QUEUED" || job.status === "RUNNING");
  const gateReport = parseGateReport(job?.result ?? null);
  const validationStatus =
    job?.status === "COMPLETED"
      ? gateReport
        ? gateReport.passed
          ? "Gate passed"
          : "Gate failed"
        : "Results need review"
      : job?.status === "FAILED"
        ? "Run failed"
        : job?.status === "CANCELLED"
          ? "Cancelled"
          : running
            ? "Validation running"
            : "Not yet validated";
  const decisions = lifecycle.data ?? [];
  const approved = decisions.some((item) => item.status === "APPROVED" || item.status === "PAPER_TRADING");
  const paper = decisions.some((item) => item.status === "PAPER_TRADING");

  return (
    <button
      type="button"
      onClick={onSelect}
      aria-pressed={selected}
      className={`rounded-xl border p-3 text-left transition ${
        selected ? "border-a/50 bg-a/10" : "border-line bg-s2/30 hover:border-line2"
      }`}
    >
      <div className="flex items-center justify-between gap-2">
        <span className="text-sm font-semibold text-tx">{strategyName}</span>
        <span className={selected ? "tag-a" : "tag"}>{selected ? "Selected" : "Open details"}</span>
      </div>
      <div className="mt-3 grid gap-2 sm:grid-cols-3">
        <div>
          <div className="text-[10px] uppercase tracking-wide text-tx3">Validation</div>
          <div className="mt-1 text-xs text-tx2">{validationStatus}</div>
        </div>
        <div>
          <div className="text-[10px] uppercase tracking-wide text-tx3">Approval</div>
          <div className="mt-1 text-xs text-tx2">{approved ? "Approved" : "Not approved"}</div>
        </div>
        <div>
          <div className="text-[10px] uppercase tracking-wide text-tx3">Paper monitoring</div>
          <div className="mt-1 text-xs text-tx2">{paper ? "Registered" : "Not registered"}</div>
        </div>
      </div>
      {stream.error && (
        <div className="mt-2 text-[11px] text-down">Live status unavailable: {stream.error}</div>
      )}
      {lifecycle.error && (
        <div className="mt-2 text-[11px] text-down">
          Lifecycle status unavailable: {lifecycle.error.message}
        </div>
      )}
    </button>
  );
}
