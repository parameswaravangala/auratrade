import { useEffect } from "react";
import clsx from "clsx";
import { Ban, CheckCircle2, CircleAlert, LoaderCircle } from "lucide-react";
import { PortfolioReport, type ExecutionJob } from "@/api/schemas";
import { useCancelExecutionJob } from "@/api/queries";
import { useExecutionJobStream } from "@/platform/jobs/useExecutionJobStream";
import { ExecutionStageRibbon, type ExecutionStage } from "@/components/jobs/ExecutionStageRibbon";
import { BacktestResult } from "@/features/playbooks/BacktestResult";

type Props = {
  id: string;
  screen: string;
  dateRange: string;
  onStatus: (id: string, status: ExecutionJob["status"]) => void;
};

export function BacktestJobCard({ id, screen, dateRange, onStatus }: Props) {
  const stream = useExecutionJobStream(id);
  const cancel = useCancelExecutionJob();
  const job = stream.job;
  const running = !job || job.status === "QUEUED" || job.status === "RUNNING";
  const parsed = PortfolioReport.safeParse(job?.result ?? null);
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

  const status = job?.status;
  useEffect(() => {
    if (status) onStatus(id, status);
  }, [id, status, onStatus]);

  return (
    <section
      className="overflow-hidden rounded-xl border border-line bg-s1"
      aria-label={screen + " backtest job"}
    >
      <header className="flex flex-wrap items-center justify-between gap-3 border-b border-line px-4 py-3">
        <div className="min-w-0">
          <h4 className="m-0 truncate text-sm font-semibold">{screen}</h4>
          <p className="m-0 mt-1 text-[10px] text-tx3">{dateRange} · Background portfolio simulation</p>
        </div>
        <div className="flex items-center gap-2">
          <span
            className={clsx(
              "tag",
              job?.status === "COMPLETED"
                ? "tag-g"
                : job?.status === "FAILED" || job?.status === "CANCELLED"
                  ? "tag-r"
                  : "tag-a",
            )}
          >
            {job?.status ?? "Connecting"}
          </span>
          {running && (
            <button
              type="button"
              className="btn btn-sec"
              disabled={cancel.isPending || !job}
              onClick={() => void cancel.mutateAsync(id)}
            >
              <Ban size={13} />
              {cancel.isPending ? "Cancelling…" : "Cancel"}
            </button>
          )}
        </div>
      </header>

      <div className="grid gap-3 p-4">
        {stages.length > 0 ? (
          <ExecutionStageRibbon stages={stages} label={screen + " execution stages"} />
        ) : (
          <div className="flex items-center gap-2 text-xs text-tx3">
            <LoaderCircle size={14} className="animate-spin" /> Loading job stages…
          </div>
        )}
        {running && (
          <div className="flex flex-wrap items-center justify-between gap-2 text-[11px] text-tx3">
            <span>
              {currentStage?.name ?? job?.message ?? "Queued"}
              {currentStage?.message ? " · " + currentStage.message : ""}
            </span>
            <span>
              {stream.connection === "connected"
                ? "Live updates connected"
                : stream.connection === "reconnecting"
                  ? "Reconnecting…"
                  : "Connecting to live updates…"}
            </span>
          </div>
        )}
        {job?.progressTotal ? (
          <div className="h-1.5 overflow-hidden rounded-full bg-line">
            <div
              className="h-full rounded-full bg-a transition-all"
              style={{
                width: `${Math.min(100, (job.progressCompleted / job.progressTotal) * 100)}%`,
              }}
            />
          </div>
        ) : null}
        {(stream.error || job?.error || cancel.error) && (
          <div role="alert" className="rounded-lg border border-dn/30 bg-dn/5 p-3 text-xs text-dn">
            {stream.error ?? job?.error ?? cancel.error?.message}
          </div>
        )}
        {job?.status === "FAILED" && (
          <div className="flex items-center gap-2 text-xs text-dn">
            <CircleAlert size={14} /> This simulation failed. You can submit it again as a new run.
          </div>
        )}
        {job?.status === "CANCELLED" && (
          <div className="flex items-center gap-2 text-xs text-tx3">
            <Ban size={14} /> Simulation cancelled.
          </div>
        )}
        {report && <BacktestResult report={report} />}
        {job?.status === "COMPLETED" && !report && (
          <div role="alert" className="text-xs text-dn">
            The job completed, but its result did not match the portfolio report schema. Please inspect
            backend logs.
          </div>
        )}
        {job?.status === "COMPLETED" && report && (
          <div className="flex items-center gap-2 text-[11px] text-up">
            <CheckCircle2 size={13} /> Simulation report received and validated.
          </div>
        )}
      </div>
    </section>
  );
}
