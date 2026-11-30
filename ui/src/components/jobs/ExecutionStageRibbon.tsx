import { AlertCircle, CheckCircle2, Circle, LoaderCircle, MinusCircle } from "lucide-react";

export type ExecutionStageStatus = "completed" | "running" | "pending" | "failed" | "skipped";

export type ExecutionStage = {
  id: string;
  label: string;
  status: ExecutionStageStatus;
  detail?: string;
  duration?: string;
  progress?: number;
};

type Props = {
  stages: ExecutionStage[];
  label?: string;
};

/**
 * Shared horizontal execution-stage ribbon.
 *
 * It deliberately renders only the state supplied by the job execution layer;
 * it does not infer percentages or advance stages on a timer.
 */
export function ExecutionStageRibbon({ stages, label = "Execution stages" }: Props) {
  return (
    <nav aria-label={label} className="rounded-xl border border-line bg-s2/30 p-3">
      <ol className="flex min-w-0 items-start gap-2 overflow-x-auto pb-1">
        {stages.map((stage, index) => {
          const Icon =
            stage.status === "completed"
              ? CheckCircle2
              : stage.status === "running"
                ? LoaderCircle
                : stage.status === "failed"
                  ? AlertCircle
                  : stage.status === "skipped"
                    ? MinusCircle
                    : Circle;
          const tone =
            stage.status === "completed"
              ? "text-up"
              : stage.status === "running"
                ? "text-a"
                : stage.status === "failed"
                  ? "text-dn"
                  : "text-tx3";
          return (
            <li
              key={stage.id}
              aria-current={stage.status === "running" ? "step" : undefined}
              aria-label={`${stage.label}: ${stage.status}`}
              className="flex min-w-[112px] flex-1 items-start gap-2"
            >
              <div className="min-w-0 flex-1">
                <div
                  className={`mb-2 flex items-center gap-1.5 whitespace-nowrap text-[11px] font-medium ${tone}`}
                >
                  <Icon size={14} className={stage.status === "running" ? "animate-spin" : ""} />
                  <span>{stage.label}</span>
                </div>
                <div className="h-1.5 overflow-hidden rounded-full bg-line">
                  <div
                    className={
                      "h-full rounded-full transition-all " +
                      (stage.status === "completed"
                        ? "bg-up"
                        : stage.status === "running"
                          ? "bg-a"
                          : stage.status === "failed"
                            ? "bg-dn"
                            : "")
                    }
                    style={{
                      width:
                        stage.status === "completed" || stage.status === "failed"
                          ? "100%"
                          : stage.status === "running" && stage.progress !== undefined
                            ? `${Math.max(0, Math.min(100, stage.progress))}%`
                            : "0%",
                    }}
                  />
                </div>
                {(stage.detail || stage.duration) && (
                  <div className="mt-1.5 flex flex-col gap-0.5 text-[10px] text-tx3">
                    {stage.detail && <span>{stage.detail}</span>}
                    {stage.duration && <span>{stage.duration}</span>}
                  </div>
                )}
              </div>
              {index < stages.length - 1 && (
                <span aria-hidden="true" className="mt-1.5 h-px w-3 shrink-0 bg-line2" />
              )}
            </li>
          );
        })}
      </ol>
    </nav>
  );
}
