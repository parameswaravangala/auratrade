import { useAccountAutonomy, useSetAccountAutonomy } from "@/api/queries";

/**
 * The account's own autonomy switch (ADR 0076, 0079), for its holder or the owner. Locked off while
 * the platform switch is off; turning the platform on again turns no account on.
 */
export function AccountAutonomyToggle({ accountId }: { accountId: number }) {
  const state = useAccountAutonomy(accountId);
  const set = useSetAccountAutonomy();
  if (!state.data) return null;
  const s = state.data;
  const locked = !s.platformEnabled && !s.accountEnabled;
  return (
    <div className="pt-autonomy">
      <button
        type="button"
        role="switch"
        aria-checked={s.accountEnabled}
        aria-label="Autonomy for this account"
        className={s.accountEnabled ? "oc-switch oc-switch-small oc-switch-on" : "oc-switch oc-switch-small"}
        disabled={set.isPending || locked}
        title={
          locked
            ? "The owner has turned autonomous paper trading off for the platform"
            : "When on, this account approves its own orders before 09:15 IST"
        }
        onClick={() => {
          set.mutate({ accountId, enabled: !s.accountEnabled });
        }}
      >
        Autonomy {s.accountEnabled ? "on" : "off"}
      </button>
      <span className="dd-muted">
        {s.autonomous ? "trading on its own" : locked ? "platform switch off" : "you approve each order"}
      </span>
      {set.isError && (
        <span className="dd-error" role="alert">
          {set.error.message}
        </span>
      )}
    </div>
  );
}
