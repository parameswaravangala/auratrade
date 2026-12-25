import { useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { z } from "zod";
import { ApiError, getJson } from "@/api/client";
import { useOwnerAudit } from "@/api/queries";
import { istWhen } from "./jobs-format";
import { AuditedSwitch } from "./AuditedSwitch";
import "./job-controls.css";

const policy = z.object({
  name: z.string(),
  revision: z.number(),
  until: z.string().nullable(),
  active: z.boolean(),
  untilTurnedOn: z.boolean(),
  actor: z.string().nullable(),
  reason: z.string().nullable(),
});
export type JobHold = z.infer<typeof policy>;
const root = "/api/v1/jobs/maintenance";
const key = ["jobs", "maintenance"] as const;
/** Who ran, paused or turned a job off, newest first. */
export function JobActivity() {
  const audit = useOwnerAudit(200);
  const [filter, setFilter] = useState("");
  const entries = audit.data?.filter(
    (e) =>
      e.action.startsWith("JOB_") && JSON.stringify(e).toLowerCase().includes(filter.trim().toLowerCase()),
  );
  return (
    <section className="jobHistory">
      <div className="jobLine">
        <input
          placeholder="Actor, job or request ID"
          aria-label="Filter job activity"
          value={filter}
          onChange={(e) => {
            setFilter(e.target.value);
          }}
        />
        <button disabled={audit.isFetching} onClick={() => void audit.refetch()}>
          Refresh activity
        </button>
        {entries && entries.length > 0 && (
          <a
            download="job-activity.json"
            href={
              "data:application/json;charset=utf-8," + encodeURIComponent(JSON.stringify(entries, null, 2))
            }
          >
            Export matches
          </a>
        )}
      </div>
      <p>
        Job actions within the latest 200 audit events. Trigger results describe dispatch, not item-level
        success.
      </p>
      {audit.isPending && <p>Loading activity…</p>}
      {audit.isError && <p role="alert">Activity unavailable. {audit.error.message}</p>}
      {entries?.length === 0 && <p>No matching activity in this window.</p>}
      {entries?.map((e) => (
        <details key={e.id}>
          <summary>
            {istWhen(e.at)} · {e.actor} · {e.action.toLowerCase().replaceAll("_", " ")} · {e.targetId}
          </summary>
          <pre>{JSON.stringify(e.details, null, 2)}</pre>
        </details>
      ))}
    </section>
  );
}

/** Which jobs are off or paused. missing: this server has no switches. */
// eslint-disable-next-line react-refresh/only-export-components -- read by the switch below
export function useJobHolds() {
  const q = useQuery({
    queryKey: key,
    queryFn: ({ signal }) => getJson(root, z.array(policy), { signal }),
    refetchInterval: (query) =>
      query.state.error instanceof ApiError && query.state.error.status === 404 ? false : 15000,
    retry: false,
  });
  const missing = q.error instanceof ApiError && q.error.status === 404;
  return {
    missing,
    error: q.isError && !missing,
    ready: q.isSuccess && !q.isError,
    active: q.data?.filter((p) => p.active) ?? [],
    of: (name: string) => q.data?.find((p) => p.name === name),
  };
}

const UNTIL_TURNED_ON = -1;
const OFF_FOR = [
  { value: UNTIL_TURNED_ON, label: "Until I turn it on again" },
  { value: 15, label: "15 minutes" },
  { value: 60, label: "1 hour" },
  { value: 240, label: "4 hours" },
];

/** A job's own switch. It governs automatic starts only; Run now still works. */
export function JobSwitch({
  name,
  hold,
  ready,
}: {
  name: string;
  hold: JobHold | undefined;
  ready: boolean;
}) {
  const client = useQueryClient();
  const save = useMutation({
    mutationFn: (change: { minutes: number; reason: string }) =>
      getJson(root + "/" + encodeURIComponent(name), policy, {
        method: "POST",
        contentType: "application/json",
        body: JSON.stringify({ ...change, revision: hold?.revision ?? 0 }),
      }),
    onSettled: () => client.invalidateQueries({ queryKey: key }),
  });
  const on = !hold?.active;
  return (
    <AuditedSwitch
      name={name}
      on={on}
      disabled={!ready}
      why="The switches could not be read."
      choices={OFF_FOR}
      explain={
        on
          ? "It will no longer start by itself, and jobs that need its result work with older data. A run in progress continues, and Run now still works."
          : "It starts again at its next time, not right now."
      }
      pending={save.isPending}
      error={save.error?.message ?? null}
      onConfirm={(reason, minutes, done) => {
        save.mutate({ minutes: on ? (minutes ?? UNTIL_TURNED_ON) : 0, reason }, { onSuccess: done });
      }}
    />
  );
}
