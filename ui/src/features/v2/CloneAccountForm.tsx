import { useState } from "react";
import { useCloneAccount } from "@/api/queries";
import type { OwnerAccountRow } from "@/api/schemas";

/**
 * Clone with changes (ADR 0079 slice 6): a new account from another account's current settings,
 * for a side-by-side comparison. Only the settings and the written go-live criteria are copied; the
 * new account starts with its own cash, no holder and autonomy off.
 */
export function CloneAccountForm({ accounts }: { accounts: OwnerAccountRow[] }) {
  const clone = useCloneAccount();
  const [source, setSource] = useState<number | undefined>(accounts[0]?.id);
  const [name, setName] = useState("");
  const [maxHold, setMaxHold] = useState("");
  const [atr, setAtr] = useState("");
  const [riskPct, setRiskPct] = useState("");
  if (accounts.length === 0) return null;
  const num = (s: string) => (s.trim() === "" ? undefined : Number(s));

  return (
    <section className="dd-card" aria-label="Clone an account">
      <h2 className="dd-h2">Clone with changes</h2>
      <p className="dd-note">
        Opens a new paper account from another&apos;s current settings, changing only what you fill in. It has
        its own cash and history, starts on the latest session, and has no holder and autonomy off.
      </p>
      <form
        className="ps-form"
        aria-label="Clone account"
        onSubmit={(e) => {
          e.preventDefault();
          if (source === undefined) return;
          clone.mutate(
            {
              accountId: source,
              request: {
                name: name.trim(),
                changes: { maxHold: num(maxHold), atrMultiple: num(atr), riskPct: num(riskPct) },
              },
            },
            {
              onSuccess: () => {
                setName("");
                setMaxHold("");
                setAtr("");
                setRiskPct("");
              },
            },
          );
        }}
      >
        <label className="ps-field">
          <span className="dd-label">From</span>
          <select
            aria-label="Clone from"
            value={source === undefined ? "" : String(source)}
            onChange={(e) => {
              setSource(Number(e.target.value));
            }}
          >
            {accounts.map((a) => (
              <option key={a.id} value={a.id}>
                {a.name}
              </option>
            ))}
          </select>
        </label>
        <label className="ps-field">
          <span className="dd-label">New name</span>
          <input
            aria-label="New account name"
            value={name}
            maxLength={80}
            onChange={(e) => {
              setName(e.target.value);
            }}
          />
        </label>
        <label className="ps-field">
          <span className="dd-label">Holding limit</span>
          <input
            aria-label="Clone holding limit"
            type="number"
            value={maxHold}
            placeholder="same"
            onChange={(e) => {
              setMaxHold(e.target.value);
            }}
          />
        </label>
        <label className="ps-field">
          <span className="dd-label">Stop (× ATR)</span>
          <input
            aria-label="Clone stop multiple"
            type="number"
            step="0.1"
            value={atr}
            placeholder="same"
            onChange={(e) => {
              setAtr(e.target.value);
            }}
          />
        </label>
        <label className="ps-field">
          <span className="dd-label">Risk per trade %</span>
          <input
            aria-label="Clone risk per trade"
            type="number"
            step="0.01"
            value={riskPct}
            placeholder="same"
            onChange={(e) => {
              setRiskPct(e.target.value);
            }}
          />
        </label>
        <button type="submit" className="dd-btn" disabled={clone.isPending || name.trim() === ""}>
          Open clone
        </button>
        {clone.isError && (
          <span className="dd-error" role="alert">
            {clone.error.message}
          </span>
        )}
        {clone.isSuccess && (
          <span className="dd-note" role="status">
            Opened {clone.data.name}, starting {clone.data.startedOn}.
          </span>
        )}
      </form>
    </section>
  );
}
