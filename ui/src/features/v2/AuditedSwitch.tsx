import { useState } from "react";

export type SwitchChoice = { value: number; label: string };

/**
 * An on/off switch whose change is asked once and kept with a reason. The switch shows what the
 * server says, never what was clicked.
 */
export function AuditedSwitch({
  name,
  on,
  explain,
  choices,
  disabled,
  why,
  pending,
  error,
  onConfirm,
}: {
  name: string;
  on: boolean;
  /** What the change will do, in plain words. */
  explain: string;
  /** Ways to turn it off, the usual one first. */
  choices?: SwitchChoice[];
  disabled?: boolean;
  /** Why it cannot be changed. */
  why?: string;
  pending: boolean;
  error: string | null;
  onConfirm: (reason: string, choice: number | undefined, done: () => void) => void;
}) {
  const [asking, setAsking] = useState(false);
  const [reason, setReason] = useState("");
  const [choice, setChoice] = useState(choices?.[0]?.value);
  const verb = on ? "Turn off" : "Turn on";
  const close = () => {
    setAsking(false);
    setReason("");
    setChoice(choices?.[0]?.value);
  };
  return (
    <>
      <button
        type="button"
        role="switch"
        aria-checked={on}
        aria-label={name}
        className="ops-switch"
        disabled={disabled === true || pending}
        title={disabled ? why : `${verb} ${name}`}
        onClick={() => {
          setAsking(true);
        }}
      >
        <span aria-hidden />
      </button>
      {asking && (
        <div
          className="ops-ask"
          onKeyDown={(e) => {
            if (e.key === "Escape" && !pending) close();
          }}
        >
          <form
            role="dialog"
            aria-modal="true"
            aria-label={`${verb} ${name}`}
            onSubmit={(e) => {
              e.preventDefault();
              const given = reason.trim();
              onConfirm(
                given.length >= 3 ? given : `${on ? "Turned off" : "Turned on"} in Operations Center`,
                on ? choice : undefined,
                close,
              );
            }}
          >
            <h3>
              {verb} {name}?
            </h3>
            <p>{explain}</p>
            {on && choices && (
              <label>
                For how long
                <select
                  value={choice}
                  onChange={(e) => {
                    setChoice(Number(e.target.value));
                  }}
                >
                  {choices.map((c) => (
                    <option key={c.value} value={c.value}>
                      {c.label}
                    </option>
                  ))}
                </select>
              </label>
            )}
            <label>
              Why (optional, kept in the history)
              <input
                maxLength={240}
                value={reason}
                onChange={(e) => {
                  setReason(e.target.value);
                }}
              />
            </label>
            {error && <p role="alert">Not changed. {error}</p>}
            <div className="ops-row">
              <button type="submit" className="ops-btn ops-btn-main" autoFocus disabled={pending}>
                {pending ? "Saving…" : verb}
              </button>
              <button type="button" className="ops-btn" disabled={pending} onClick={close}>
                Cancel
              </button>
            </div>
          </form>
        </div>
      )}
    </>
  );
}
