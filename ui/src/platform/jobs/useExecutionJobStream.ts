import { useEffect, useState } from "react";
import { getJson } from "@/api/client";
import { ExecutionJob, ExecutionJobEvent, type ExecutionJob as ExecutionJobSnapshot } from "@/api/schemas";

type Connection = "idle" | "connecting" | "connected" | "reconnecting";
type StreamState = {
  jobId: string | null;
  job: ExecutionJobSnapshot | null;
  connection: Connection;
  error: string | null;
};

/** Subscribe to a persisted execution job over SSE. EventSource reconnects automatically. */
export function useExecutionJobStream(jobId: string | null) {
  const [state, setState] = useState<StreamState>({
    jobId: null,
    job: null,
    connection: "idle",
    error: null,
  });

  useEffect(() => {
    if (!jobId) return;

    let active = true;
    let receivedEvent = false;

    getJson("/dev/execution-jobs/" + encodeURIComponent(jobId), ExecutionJob)
      .then((snapshot) => {
        if (!active || receivedEvent) return;
        setState((previous) => ({
          jobId,
          job: snapshot,
          connection: previous.jobId === jobId ? previous.connection : "connecting",
          error: previous.jobId === jobId ? previous.error : null,
        }));
      })
      .catch((cause: unknown) => {
        if (!active) return;
        setState((previous) => ({
          jobId,
          job: previous.jobId === jobId ? previous.job : null,
          connection: previous.jobId === jobId ? previous.connection : "connecting",
          error: cause instanceof Error ? cause.message : "Unable to load execution job",
        }));
      });

    const stream = new EventSource("/dev/execution-jobs/" + encodeURIComponent(jobId) + "/events");
    stream.onopen = () => {
      if (!active) return;
      setState((previous) => ({
        jobId,
        job: previous.jobId === jobId ? previous.job : null,
        connection: "connected",
        error: previous.jobId === jobId ? previous.error : null,
      }));
    };
    stream.onerror = () => {
      if (!active) return;
      setState((previous) => ({
        jobId,
        job: previous.jobId === jobId ? previous.job : null,
        connection: "reconnecting",
        error: previous.jobId === jobId ? previous.error : null,
      }));
    };
    stream.addEventListener("job", (raw) => {
      if (!active) return;
      try {
        const payload: unknown = JSON.parse((raw as MessageEvent<string>).data);
        const parsed = ExecutionJobEvent.safeParse(payload);
        if (parsed.success) {
          receivedEvent = true;
          const terminal = ["COMPLETED", "FAILED", "CANCELLED"].includes(parsed.data.job.status);
          setState({
            jobId,
            job: parsed.data.job,
            connection: terminal ? "idle" : "connected",
            error: parsed.data.job.error,
          });
          if (terminal) stream.close();
        } else {
          setState((previous) => ({
            jobId,
            job: previous.jobId === jobId ? previous.job : null,
            connection: previous.jobId === jobId ? previous.connection : "connecting",
            error: "Received an invalid execution progress event",
          }));
        }
      } catch {
        setState((previous) => ({
          jobId,
          job: previous.jobId === jobId ? previous.job : null,
          connection: previous.jobId === jobId ? previous.connection : "connecting",
          error: "Could not parse execution progress event",
        }));
      }
    });

    return () => {
      active = false;
      stream.close();
    };
  }, [jobId]);

  const current = state.jobId === jobId;
  return {
    job: current ? state.job : null,
    connection: !jobId ? "idle" : current ? state.connection : "connecting",
    error: current ? state.error : null,
  };
}
