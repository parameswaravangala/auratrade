import { useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { z } from "zod";
import { ApiError, getJson } from "@/api/client";
import { useOwnerAudit } from "@/api/queries";
import type { ScheduledJobView } from "@/api/schemas";
import { istWhen } from "./jobs-format";
import "./job-controls.css";

const policy = z.object({
  name: z.string(),
  revision: z.number(),
  until: z.string().nullable(),
  active: z.boolean(),
  actor: z.string().nullable(),
  reason: z.string().nullable(),
});
type Policy = z.infer<typeof policy>;
const root = "/api/v1/jobs/maintenance";
const key = ["jobs", "maintenance"] as const;
function History() {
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
function EditHold({ selected, close }: { selected: Policy; close: () => void }) {
  const client = useQueryClient();
  const [reason, setReason] = useState("");
  const [minutes, setMinutes] = useState(selected.active ? 0 : 15);
  const save = useMutation({
    mutationFn: () =>
      getJson(root + "/" + encodeURIComponent(selected.name), policy, {
        method: "POST",
        contentType: "application/json",
        body: JSON.stringify({ minutes, reason: reason.trim(), revision: selected.revision }),
      }),
    onSettled: async () => {
      await client.invalidateQueries({ queryKey: key });
    },
  });
  return (
    <form
      className="jobEdit"
      onSubmit={(e) => {
        e.preventDefault();
        if (!save.isPending && reason.trim().length >= 3) save.mutate();
      }}
    >
      <strong>
        {selected.name} · revision {selected.revision}
      </strong>
      <p>
        Only future automatic starts are affected. Current runs continue. Manual runs still follow the global
        execution switch. Resuming allows the next eligible trigger and does not start a run now.
      </p>
      {selected.active && (
        <p>
          Paused by {selected.actor} until {selected.until && istWhen(selected.until)} · {selected.reason}
        </p>
      )}
      <div className="jobLine">
        <label>
          Automatic starts
          <select
            value={minutes}
            disabled={save.isPending}
            onChange={(e) => {
              setMinutes(Number(e.target.value));
            }}
          >
            {selected.active && <option value={0}>Resume</option>}
            {[15, 60, 240].map((n) => (
              <option key={n} value={n}>
                Pause for {n} minutes
              </option>
            ))}
          </select>
        </label>
        <label>
          Reason for audit
          <input
            required
            minLength={3}
            maxLength={240}
            disabled={save.isPending}
            value={reason}
            placeholder="Why is this needed?"
            onChange={(e) => {
              setReason(e.target.value);
            }}
          />
        </label>
        <button
          type="submit"
          disabled={reason.trim().length < 3 || save.isPending || save.isSuccess || save.isError}
        >
          {save.isPending ? "Saving…" : minutes === 0 ? "Confirm resume" : "Confirm pause"}
        </button>
        <button type="button" disabled={save.isPending} onClick={close}>
          {save.isSuccess ? "Done" : "Close"}
        </button>
      </div>
      {save.isError && <p role="alert">{save.error.message} Close and reopen to use the latest settings.</p>}
      {save.data && (
        <p role="status">
          Saved revision {save.data.revision}.{" "}
          {save.data.active ? "Automatic starts paused." : "Hold released."}
        </p>
      )}
    </form>
  );
}
export function JobControls({ jobs, issues }: { jobs: ScheduledJobView[]; issues: ScheduledJobView[] }) {
  const holds = useQuery({
    queryKey: key,
    queryFn: ({ signal }) => getJson(root, z.array(policy), { signal }),
    refetchInterval: (query) =>
      query.state.error instanceof ApiError && query.state.error.status === 404 ? false : 15000,
    retry: false,
  });
  const missing = holds.error instanceof ApiError && holds.error.status === 404;
  const [edit, setEdit] = useState<Policy | null>(null);
  const [panel, setPanel] = useState<"attention" | "holds" | "audit" | null>(null);
  const [filter, setFilter] = useState("");
  const active = holds.data?.filter((p) => p.active) ?? [];

  const rows = (panel === "attention" ? issues : jobs).filter((j) =>
    (j.name + " " + (j.purpose ?? "")).toLowerCase().includes(filter.trim().toLowerCase()),
  );
  return (
    <section className="jobTools" aria-label="Operator controls">
      <div className="jobLine">
        {(["attention", "holds", "audit"] as const)
          .filter((p) => !missing || p !== "holds")
          .map((p) => (
            <button
              key={p}
              aria-pressed={panel === p}
              onClick={() => {
                setPanel(panel === p ? null : p);
                setFilter("");
                setEdit(null);
              }}
            >
              {p === "attention"
                ? "Needs attention (" + String(issues.length) + ")"
                : p === "holds"
                  ? "Schedule holds (" + (holds.isError || !holds.data ? "—" : String(active.length)) + ")"
                  : "Job activity"}
            </button>
          ))}
        <button hidden={missing} disabled={holds.isFetching} onClick={() => void holds.refetch()}>
          Refresh holds
        </button>
      </div>
      {holds.isError && (
        <p role="alert">
          {missing
            ? "Schedule holds are disabled here. Job activity remains available."
            : "Schedule holds unavailable. Check service access before relying on the listed schedule."}
        </p>
      )}
      {active.map((p) => (
        <p className="holdNote" key={p.name}>
          {p.name} · Automatic starts paused until {p.until && istWhen(p.until)} · {p.reason}
        </p>
      ))}
      {panel === "audit" && <History />}
      {panel && panel !== "audit" && (
        <>
          <input
            aria-label="Find a scheduled job"
            placeholder="Find a scheduled job"
            value={filter}
            onChange={(e) => {
              setFilter(e.target.value);
            }}
          />
          {edit && (
            <EditHold
              key={edit.name}
              selected={edit}
              close={() => {
                setEdit(null);
              }}
            />
          )}
          {rows.length === 0 && (
            <p>{filter ? "No matching jobs." : "No current or recent job issues reported."}</p>
          )}
          {rows.map((j) => {
            const current = holds.data?.find((p) => p.name === j.name) ?? {
              name: j.name,
              active: false,
              revision: 0,
              reason: null,
              actor: null,
              until: null,
            };
            return (
              <div className="jobEntry" key={j.name}>
                <div>
                  <strong>{j.name}</strong> · {j.status}
                  <p>{j.statusDetail || j.purpose}</p>
                  {panel === "attention" && (
                    <small>
                      {j.owed.error ||
                        (j.history.some(
                          (r) => r.status === "FAILED" || r.itemsFailed > 0 || r.status === "PARTIAL",
                        )
                          ? "Recent run had failures or partial results. Open the scheduled job below for history."
                          : "Review current job status.")}
                    </small>
                  )}
                </div>
                <button
                  hidden={missing}
                  disabled={!!edit || !holds.data || holds.isError}
                  onClick={() => {
                    setEdit(current);
                  }}
                >
                  {current.active ? "Edit or resume" : "Pause schedule"}
                </button>
              </div>
            );
          })}
        </>
      )}
    </section>
  );
}
