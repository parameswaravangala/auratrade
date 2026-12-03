import { useState } from "react";
import { useAccountSettings, useEditAccountSettings } from "@/api/queries";
import type { AccountSettings, SettingsEdit } from "@/api/schemas";

const pct = (fraction: number) => Math.round(fraction * 10000) / 100;

function describe(s: AccountSettings): string {
  return [
    s.screen,
    `${String(s.maxPositions)} positions`,
    `risk ${String(pct(s.riskPerTrade))}%`,
    `max ${String(pct(s.maxPosition))}%`,
    `stop ${String(s.atrMultiple)} × ATR`,
    `hold ${String(s.maxHoldSessions)}`,
    s.regimeFilter ? "regime on" : "regime off",
    `slippage ${String(s.slippageBps)} bps`,
  ].join(" · ");
}

/**
 * The account's trading settings as versions (ADR 0079 slice 5). An edit applies to this account
 * only, from the next trading session; open positions keep their stop and holding limit. A change
 * restarts the go-live clock.
 */
export function AccountSettingsPanel({ accountId, readOnly }: { accountId: number; readOnly: boolean }) {
  const view = useAccountSettings(accountId);
  const edit = useEditAccountSettings();
  const [form, setForm] = useState<Record<string, string>>({});
  const [reason, setReason] = useState("");

  if (view.isPending) return <p className="dd-note">Loading settings…</p>;
  if (view.isError) return <p className="dd-error">The settings could not be loaded.</p>;
  const v = view.data;
  const latest = v.versions[v.versions.length - 1];
  if (!latest) return null;
  const cur = latest.settings;

  const field = (key: string, label: string, value: string, type = "number", step?: string) => (
    <label className="ps-field">
      <span className="dd-label">{label}</span>
      <input
        type={type}
        step={step}
        aria-label={label}
        value={form[key] ?? value}
        onChange={(e) => {
          setForm({ ...form, [key]: e.target.value });
        }}
      />
    </label>
  );

  const submit = () => {
    const num = (k: string) => (form[k] === undefined || form[k] === "" ? undefined : Number(form[k]));
    const body: SettingsEdit = {
      screen: form.screen,
      maxPositions: num("maxPositions"),
      riskPct: num("riskPct"),
      maxPositionPct: num("maxPositionPct"),
      atrMultiple: num("atrMultiple"),
      maxHold: num("maxHold"),
      regime: form.regime === undefined ? undefined : form.regime === "on",
      slippageBps: num("slippageBps"),
      reason,
    };
    edit.mutate(
      { accountId, edit: body },
      {
        onSuccess: () => {
          setForm({});
          setReason("");
        },
      },
    );
  };

  return (
    <section className="dd-card" aria-label="Settings versions">
      <h2 className="dd-h2">Settings versions</h2>
      <p className="dd-note">
        A change applies to this account only, from the next trading session. Open positions keep their stop
        and holding limit. Changing trading settings restarts the go-live clock.
      </p>
      <table className="dd-table" aria-label="Settings history">
        <thead>
          <tr>
            <th>Version</th>
            <th>From</th>
            <th>Settings</th>
            <th>Why</th>
            <th>By</th>
          </tr>
        </thead>
        <tbody>
          {[...v.versions].reverse().map((s) => (
            <tr key={s.version}>
              <td>v{s.version}</td>
              <td>{s.effectiveFrom}</td>
              <td>{describe(s.settings)}</td>
              <td>{s.reason}</td>
              <td>{s.createdBy}</td>
            </tr>
          ))}
        </tbody>
      </table>

      {!readOnly && (
        <form
          className="ps-form"
          aria-label="Change settings"
          onSubmit={(e) => {
            e.preventDefault();
            submit();
          }}
        >
          <label className="ps-field">
            <span className="dd-label">Screen</span>
            <select
              aria-label="Screen"
              value={form.screen ?? cur.screen}
              onChange={(e) => {
                setForm({ ...form, screen: e.target.value });
              }}
            >
              {v.screens.map((s) => (
                <option key={s.name} value={s.name} title={s.description}>
                  {s.name}
                </option>
              ))}
            </select>
          </label>
          {field("maxPositions", "Max positions", String(cur.maxPositions))}
          {field("riskPct", "Risk per trade %", String(pct(cur.riskPerTrade)), "number", "0.01")}
          {field("maxPositionPct", "Max position %", String(pct(cur.maxPosition)), "number", "0.1")}
          {field("atrMultiple", "Stop (× ATR)", String(cur.atrMultiple), "number", "0.1")}
          {field("maxHold", "Holding limit (sessions)", String(cur.maxHoldSessions))}
          {field("slippageBps", "Slippage (bps)", String(cur.slippageBps))}
          <label className="ps-field">
            <span className="dd-label">Regime filter</span>
            <select
              aria-label="Regime filter"
              value={form.regime ?? (cur.regimeFilter ? "on" : "off")}
              onChange={(e) => {
                setForm({ ...form, regime: e.target.value });
              }}
            >
              <option value="on">on</option>
              <option value="off">off</option>
            </select>
          </label>
          <label className="ps-field ps-reason">
            <span className="dd-label">Why (kept with the version)</span>
            <input
              aria-label="Why"
              value={reason}
              maxLength={500}
              onChange={(e) => {
                setReason(e.target.value);
              }}
            />
          </label>
          <button type="submit" className="dd-btn" disabled={edit.isPending || reason.trim() === ""}>
            Save as v{latest.version + 1}
          </button>
          {edit.isError && (
            <span className="dd-error" role="alert">
              {edit.error.message}
            </span>
          )}
          {edit.isSuccess && (
            <span className="dd-note" role="status">
              Saved v{edit.data.version}; applies from {edit.data.effectiveFrom}.
            </span>
          )}
        </form>
      )}
    </section>
  );
}
