import { useState } from "react";
import { useResetAccount } from "@/api/queries";
import type { AccountResetResult, AccountStatus } from "@/api/schemas";

const TABLE_LABEL: Record<string, string> = {
  paper_order: "orders",
  paper_position: "holdings",
  paper_trade: "closed trades",
  paper_equity: "equity sessions",
  paper_review: "reviews",
  paper_signal_snapshot: "signal snapshots",
};

function archived(r: AccountResetResult): string {
  const parts = Object.entries(r.removed)
    .filter(([, n]) => n > 0)
    .map(([table, n]) => `${String(n)} ${TABLE_LABEL[table] ?? table}`);
  return parts.length === 0 ? "nothing to archive" : `archived ${parts.join(", ")}`;
}

/**
 * Owner only (ADR 0085): reset the account's portfolio. Asks for a reason and a second click; the
 * old record is archived on the server, never deleted.
 */
export function AccountResetControl(props: { accountId: number; name: string; status: AccountStatus }) {
  const reset = useResetAccount();
  const [open, setOpen] = useState(false);
  const [reason, setReason] = useState("");
  const { accountId, name, status } = props;
  if (status !== "ACTIVE" && status !== "PAUSED") {
    return null;
  }
  if (!open) {
    return (
      <div className="oc-reset">
        <button
          type="button"
          className="dd-btn"
          aria-label={`Reset ${name}`}
          onClick={() => {
            reset.reset();
            setOpen(true);
          }}
        >
          Reset…
        </button>
        {reset.isSuccess && (
          <span className="oc-reset-done" role="status">
            Reset: starts {reset.data.startedOn} with {reset.data.cash.toLocaleString("en-IN")};{" "}
            {archived(reset.data)}.
          </span>
        )}
      </div>
    );
  }
  return (
    <div className="oc-reset oc-reset-open" role="group" aria-label={`Reset ${name}`}>
      <p className="oc-reset-note">
        Archives every order, holding, trade and equity session of {name}, then starts it again with its
        initial cash from today&apos;s session (or the next one). Settings, watchlist, holder and autonomy
        stay; the go-live clock restarts.
      </p>
      <input
        className="oc-reset-reason"
        aria-label={`Reason for resetting ${name}`}
        placeholder="why, for the audit log"
        maxLength={500}
        value={reason}
        onChange={(e) => {
          setReason(e.target.value);
        }}
      />
      <button
        type="button"
        className="dd-btn dd-btn-danger"
        disabled={reset.isPending || reason.trim().length === 0}
        aria-label={`Confirm resetting ${name}`}
        onClick={() => {
          reset.mutate(
            { accountId, reason: reason.trim() },
            {
              onSuccess: () => {
                setOpen(false);
                setReason("");
              },
            },
          );
        }}
      >
        Archive and reset
      </button>
      <button
        type="button"
        className="dd-btn"
        disabled={reset.isPending}
        onClick={() => {
          setOpen(false);
        }}
      >
        Cancel
      </button>
      {reset.isError && (
        <span className="dd-error" role="alert">
          {reset.error.message}
        </span>
      )}
    </div>
  );
}
