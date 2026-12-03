import { useState } from "react";
import { useCreateUser, useOwnerUsers, useResetPassword, useSetUserActive } from "@/api/queries";
import type { OwnerUser, UserWithPassword } from "@/api/schemas";
import { istDayMonth, istHm } from "@/lib/time";

/**
 * People who sign in (ADR 0079): add a user, reset a password, disable or enable. One-time
 * passwords are shown once here and must be changed at the user's first sign-in.
 */
export function OwnerUsersPanel() {
  const users = useOwnerUsers();
  const create = useCreateUser();
  const reset = useResetPassword();
  const setActive = useSetUserActive();
  const [username, setUsername] = useState("");
  const [displayName, setDisplayName] = useState("");
  const [role, setRole] = useState<"ACCOUNT_USER" | "OWNER">("ACCOUNT_USER");
  const [issued, setIssued] = useState<UserWithPassword | null>(null);
  const error = create.error ?? reset.error ?? setActive.error;

  return (
    <section className="dd-card" aria-label="Users">
      <h2 className="dd-h2">Users</h2>
      <form
        className="oc-user-form"
        aria-label="Add user"
        onSubmit={(e) => {
          e.preventDefault();
          create.mutate(
            { username: username.trim(), displayName: displayName.trim(), role },
            {
              onSuccess: (r) => {
                setIssued(r);
                setUsername("");
                setDisplayName("");
              },
            },
          );
        }}
      >
        <label>
          <span className="dd-label">Username</span>
          <input
            required
            value={username}
            onChange={(e) => {
              setUsername(e.target.value);
            }}
          />
        </label>
        <label>
          <span className="dd-label">Display name</span>
          <input
            required
            value={displayName}
            onChange={(e) => {
              setDisplayName(e.target.value);
            }}
          />
        </label>
        <label>
          <span className="dd-label">Role</span>
          <select
            value={role}
            onChange={(e) => {
              setRole(e.target.value === "OWNER" ? "OWNER" : "ACCOUNT_USER");
            }}
          >
            <option value="ACCOUNT_USER">Account user</option>
            <option value="OWNER">Owner</option>
          </select>
        </label>
        <button type="submit" className="oc-switch" disabled={create.isPending}>
          Add user
        </button>
      </form>

      {issued && (
        <div className="oc-issued" role="status">
          One-time password for <b>{issued.user.username}</b>: <code>{issued.oneTimePassword}</code>. Hand it
          over yourself; it is shown only now, and they must change it at first sign-in.{" "}
          <button
            type="button"
            className="oc-link"
            onClick={() => {
              setIssued(null);
            }}
          >
            Hide
          </button>
        </div>
      )}
      {error && (
        <p className="dd-error" role="alert">
          {error.message}
        </p>
      )}

      {users.isPending && <p className="dd-note">Loading users…</p>}
      {users.isError && <p className="dd-error">The users could not be loaded.</p>}
      {users.data && (
        <div className="oc-scroll">
          <table className="dd-table" aria-label="Users">
            <thead>
              <tr>
                <th>User</th>
                <th>Role</th>
                <th>Status</th>
                <th>Last sign-in</th>
                <th>Accounts</th>
                <th>
                  <span className="sr-only">Actions</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {users.data.map((u) => (
                <UserRow
                  key={u.id}
                  u={u}
                  busy={reset.isPending || setActive.isPending}
                  onReset={() => {
                    reset.mutate(u.id, {
                      onSuccess: (r) => {
                        setIssued(r);
                      },
                    });
                  }}
                  onActive={(active) => {
                    setActive.mutate({ userId: u.id, active });
                  }}
                />
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}

function UserRow(props: {
  u: OwnerUser;
  busy: boolean;
  onReset: () => void;
  onActive: (on: boolean) => void;
}) {
  const u = props.u;
  const status = !u.active
    ? "Disabled"
    : u.lockedUntil && new Date(u.lockedUntil) > new Date()
      ? "Locked"
      : u.mustChangePassword
        ? "Must change password"
        : "Active";
  return (
    <tr>
      <th scope="row">
        {u.displayName}
        <div className="dd-muted">{u.username}</div>
      </th>
      <td>{u.role === "OWNER" ? "Owner" : "Account user"}</td>
      <td>{status}</td>
      <td>
        {u.lastSignInAt
          ? `${istDayMonth(new Date(u.lastSignInAt))} ${istHm(new Date(u.lastSignInAt))} IST`
          : "never"}
      </td>
      <td>{u.accounts.length === 0 ? "none" : u.accounts.map((a) => `#${String(a)}`).join(", ")}</td>
      <td className="oc-actions">
        <button type="button" className="oc-link" disabled={props.busy} onClick={props.onReset}>
          Reset password
        </button>
        <button
          type="button"
          className="oc-link"
          disabled={props.busy}
          onClick={() => {
            props.onActive(!u.active);
          }}
        >
          {u.active ? "Disable" : "Enable"}
        </button>
      </td>
    </tr>
  );
}
