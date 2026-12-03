import { useState } from "react";
import { useMe, useSignOut } from "@/api/queries";
import { ChangePasswordPage } from "./ChangePasswordPage";
import "./auth.css";

/** The signed-in user, with change password and sign out. */
export function UserMenu({ className }: { className?: string }) {
  const me = useMe();
  const signOut = useSignOut();
  const [open, setOpen] = useState(false);
  const [password, setPassword] = useState(false);
  if (!me.data) return null;
  const u = me.data;

  return (
    <div className={className ? `user-menu ${className}` : "user-menu"}>
      <button
        type="button"
        className="user-menu-button"
        aria-haspopup="menu"
        aria-expanded={open}
        aria-label={`Signed in as ${u.username}`}
        onClick={() => {
          setOpen(!open);
        }}
      >
        <span className="user-menu-initial">{u.displayName.slice(0, 1).toUpperCase()}</span>
        <span className="user-menu-name">
          {u.displayName}
          <small>{u.role === "OWNER" ? "Owner" : "Account user"}</small>
        </span>
      </button>
      {open && (
        <div className="user-menu-pop" role="menu">
          <button
            type="button"
            role="menuitem"
            onClick={() => {
              setPassword(true);
              setOpen(false);
            }}
          >
            Change password
          </button>
          <button
            type="button"
            role="menuitem"
            onClick={() => {
              signOut.mutate();
            }}
          >
            Sign out
          </button>
        </div>
      )}
      {password && (
        <div className="auth-overlay" role="dialog" aria-label="Change password dialog">
          <ChangePasswordPage
            onDone={() => {
              setPassword(false);
            }}
          />
        </div>
      )}
    </div>
  );
}
