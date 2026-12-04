import { useState } from "react";
import { useSignIn } from "@/api/queries";

/** Username and password (ADR 0079). Paper trading only; there is no self sign-up. */
export function SignInPage() {
  const signIn = useSignIn();
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");

  return (
    <div className="auth-page">
      <form
        className="auth-card"
        aria-label="Sign in"
        onSubmit={(e) => {
          e.preventDefault();
          signIn.mutate({ username: username.trim(), password });
        }}
      >
        <h1>AuraTrade</h1>
        <p className="auth-muted">Sign in to continue. Paper trading only.</p>
        <label>
          <span>Username</span>
          <input
            autoComplete="username"
            autoFocus
            required
            value={username}
            onChange={(e) => {
              setUsername(e.target.value);
            }}
          />
        </label>
        <label>
          <span>Password</span>
          <input
            type="password"
            autoComplete="current-password"
            required
            value={password}
            onChange={(e) => {
              setPassword(e.target.value);
            }}
          />
        </label>
        {signIn.isError && (
          <p className="auth-error" role="alert">
            {signIn.error.message}
          </p>
        )}
        <button type="submit" className="auth-primary" disabled={signIn.isPending}>
          {signIn.isPending ? "Signing in…" : "Sign in"}
        </button>
        <p className="auth-muted">
          Accounts are created by the platform owner. Forgot your password? Ask the owner to reset it.
        </p>
      </form>
    </div>
  );
}
