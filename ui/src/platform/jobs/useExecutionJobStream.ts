import { useEffect, useState } from "react";
import { getJson } from "@/api/client";
import { ExecutionJob, ExecutionJobEvent, type ExecutionJob as ExecutionJobSnapshot } from "@/api/schemas";

/** Subscribe to a persisted execution job over SSE. EventSource reconnects automatically. */
export function useExecutionJobStream(jobId: string | null) {
  const [job, setJob] = useState<ExecutionJobSnapshot | null>(null);
  const [connection, setConnection] = useState<"idle" | "connecting" | "connected" | "reconnecting">("idle");
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (!jobId) {
      setJob(null);
      setConnection("idle");
      setError(null);
      return;
    }

    let active = true;
    let receivedEvent = false;
    setJob(null);
    setConnection("connecting");
    setError(null);

    getJson("/dev/execution-jobs/" + encodeURIComponent(jobId), ExecutionJob)
      .then((snapshot) => {
        if (active && !receivedEvent) setJob(snapshot);
      })
      .catch((cause: unknown) => {
        if (active) setError(cause instanceof Error ? cause.message : "Unable to load execution job");
      });

    const stream = new EventSource("/dev/execution-jobs/" + encodeURIComponent(jobId) + "/events");
    stream.onopen = () => {
      if (active) setConnection("connected");
    };
    stream.onerror = () => {
      if (active) setConnection("reconnecting");
    };
    stream.addEventListener("job", (raw) => {
      if (!active) return;
      try {
        const payload: unknown = JSON.parse((raw as MessageEvent<string>).data);
        const parsed = ExecutionJobEvent.safeParse(payload);
        if (parsed.success) {
          receivedEvent = true;
          setJob(parsed.data.job);
          setError(parsed.data.job.error);
          if (["COMPLETED", "FAILED", "CANCELLED"].includes(parsed.data.job.status)) {
            setConnection("idle");
            stream.close();
          }
        } else {
          setError("Received an invalid execution progress event");
        }
      } catch {
        setError("Could not parse execution progress event");
      }
    });

    return () => {
      active = false;
      stream.close();
    };
  }, [jobId]);

  return { job, connection, error };
}
