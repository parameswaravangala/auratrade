import { useState } from "react";
import { useChangePassword, useSignOut } from "@/api/queries";

const MIN_LENGTH = 12;

/**
 * Change your own password. Forced after a one-time password (nothing else is reachable until it is
 * done); otherwise opened from the user menu.
 */
export function ChangePasswordPage({ forced = false, onDone }: { forced?: boolean; onDone?: () => void }) {
  const change = useChangePassword();
  const signOut = useSignOut();
  const [current, setCurrent] = useState("");
  const [next, setNext] = useState("");
  const [repeat, setRepeat] = useState("");
  const mismatch = repeat.length > 0 && next !== repeat;
  const tooShort = next.length > 0 && next.length < MIN_LENGTH;

  return (
    <div className={forced ? "auth-page" : undefined}>
      <form
        className="auth-card"
        aria-label="Change password"
        onSubmit={(e) => {
          e.preventDefault();
          if (mismatch || tooShort) return;
          change.mutate(
            { currentPassword: current, newPassword: next },
            {
              onSuccess: () => {
                setCurrent("");
                setNext("");
                setRepeat("");
                onDone?.();
              },
            },
          );
        }}
      >
        <h1>{forced ? "Choose your password" : "Change password"}</h1>
        {forced && (
          <p className="auth-muted">
            You signed in with a one-time password. Choose your own before you continue.
          </p>
        )}
        <label>
          <span>Current password</span>
          <input
            type="password"
            autoComplete="current-password"
            required
            value={current}
            onChange={(e) => {
              setCurrent(e.target.value);
            }}
          />
        </label>
        <label>
          <span>New password (at least {MIN_LENGTH} characters)</span>
          <input
            type="password"
            autoComplete="new-password"
            required
            value={next}
            onChange={(e) => {
              setNext(e.target.value);
            }}
          />
        </label>
        <label>
          <span>New password again</span>
          <input
            type="password"
            autoComplete="new-password"
            required
            value={repeat}
            onChange={(e) => {
              setRepeat(e.target.value);
            }}
          />
        </label>
        {tooShort && <p className="auth-error">At least {MIN_LENGTH} characters.</p>}
        {mismatch && <p className="auth-error">The two new passwords differ.</p>}
        {change.isError && (
          <p className="auth-error" role="alert">
            {change.error.message}
          </p>
        )}
        {change.isSuccess && !forced && <p className="auth-muted">Password changed.</p>}
        <div className="auth-actions">
          <button type="submit" className="auth-primary" disabled={change.isPending || mismatch || tooShort}>
            {change.isPending ? "Saving…" : "Save password"}
          </button>
          {forced ? (
            <button
              type="button"
              className="auth-secondary"
              onClick={() => {
                signOut.mutate();
              }}
            >
              Sign out
            </button>
          ) : (
            onDone && (
              <button type="button" className="auth-secondary" onClick={onDone}>
                Close
              </button>
            )
          )}
        </div>
      </form>
    </div>
  );
}
