import { useQueryClient } from "@tanstack/react-query";
import { useEffect, type ReactNode } from "react";
import { ApiError, onAuthEvent } from "@/api/client";
import { authKeys, useMe } from "@/api/queries";
import { ChangePasswordPage } from "./ChangePasswordPage";
import { SignInPage } from "./SignInPage";
import "./auth.css";

/**
 * Nothing but the sign-in page until someone is signed in (ADR 0079), and nothing but the password
 * page while a one-time password is still in use. Any 401 from the backend brings the sign-in page
 * back.
 */
export function AuthGate({ children }: { children: ReactNode }) {
  const me = useMe();
  const qc = useQueryClient();

  useEffect(
    () =>
      onAuthEvent(() => {
        void qc.invalidateQueries({ queryKey: authKeys.me });
      }),
    [qc],
  );

  if (me.isPending) return <p className="auth-loading">Checking your session…</p>;
  if (me.isError) {
    if (me.error instanceof ApiError && me.error.status === 401) return <SignInPage />;
    return (
      <div className="auth-page">
        <div className="auth-card" role="alert">
          <h1>AuraTrade</h1>
          <p>The backend could not be reached: {me.error.message}</p>
          <button
            type="button"
            className="auth-primary"
            onClick={() => {
              void me.refetch();
            }}
          >
            Try again
          </button>
        </div>
      </div>
    );
  }
  if (me.data.mustChangePassword) return <ChangePasswordPage forced />;
  return <>{children}</>;
}
