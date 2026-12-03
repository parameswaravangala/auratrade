import clsx from "clsx";
import { useState } from "react";
import { useSetAccountStatus } from "@/api/queries";
import type { AccountStatus } from "@/api/schemas";

const LABEL: Record<AccountStatus, string> = {
  ACTIVE: "Active",
  PAUSED: "Paused",
  CLOSING: "Closing",
  CLOSED: "Closed",
};

const HINT: Record<AccountStatus, string> = {
  ACTIVE: "Proposes entries and exits.",
  PAUSED: "No new entries; stops, holding limits and reviews still run.",
  CLOSING: "Every holding is proposed for sale; closes once nothing is held.",
  CLOSED: "Read-only, kept for history.",
};

/** The account's lifecycle pill (ADR 0079 slice 4). */
export function AccountStatusPill({ status }: { status: AccountStatus }) {
  return (
    <span className={clsx("oc-status", `oc-status-${status.toLowerCase()}`)} title={HINT[status]}>
      {LABEL[status]}
    </span>
  );
}

/**
 * Pause, resume and close (ADR 0079 slice 4). Leaving ACTIVE turns the account's autonomy off and
 * withdraws its unfilled BUY orders; closing asks for a second click.
 */
export function AccountStatusControl(props: { accountId: number; name: string; status: AccountStatus }) {
  const set = useSetAccountStatus();
  const [confirmClose, setConfirmClose] = useState(false);
  const { accountId, name, status } = props;
  const go = (to: AccountStatus) => {
    setConfirmClose(false);
    set.mutate({ accountId, status: to });
  };
  return (
    <div className="oc-lifecycle">
      <AccountStatusPill status={status} />
      {status === "ACTIVE" && (
        <button
          type="button"
          className="dd-btn"
          disabled={set.isPending}
          aria-label={`Pause ${name}`}
          onClick={() => {
            go("PAUSED");
          }}
        >
          Pause
        </button>
      )}
      {(status === "PAUSED" || status === "CLOSING") && (
        <button
          type="button"
          className="dd-btn"
          disabled={set.isPending}
          aria-label={`Resume ${name}`}
          onClick={() => {
            go("ACTIVE");
          }}
        >
          Resume
        </button>
      )}
      {(status === "ACTIVE" || status === "PAUSED") &&
        (confirmClose ? (
          <button
            type="button"
            className="dd-btn dd-btn-danger"
            disabled={set.isPending}
            aria-label={`Confirm closing ${name}`}
            onClick={() => {
              go("CLOSING");
            }}
          >
            Sell everything and close
          </button>
        ) : (
          <button
            type="button"
            className="dd-btn"
            disabled={set.isPending}
            aria-label={`Close ${name}`}
            onClick={() => {
              setConfirmClose(true);
            }}
          >
            Close…
          </button>
        ))}
      {set.isError && (
        <span className="dd-error" role="alert">
          {set.error.message}
        </span>
      )}
    </div>
  );
}
