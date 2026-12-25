import clsx from "clsx";
import { useState } from "react";
import {
  useAutonomyEvents,
  useOwnerAudit,
  useOwnerConsole,
  useOwnerUsers,
  useSetAutonomy,
  useSetHolder,
} from "@/api/queries";
import type { AutonomyEvent, OwnerAccountRow, OwnerConsole, OwnerUser, ShadowRow } from "@/api/schemas";
import { AccountStatusControl } from "./AccountStatusControl";
import { CloneAccountForm } from "./CloneAccountForm";
import { AuditTable } from "./AuditTable";
import { Link } from "@tanstack/react-router";
import { OwnerUsersPanel } from "./OwnerUsersPanel";
import { formatInt, formatPrice, formatSigned } from "@/lib/format";
import { istDayMonth, istHm } from "@/lib/time";
import "./decision-desk-v2.css";
import "./owner-console-v2.css";

/**
 * The owner's console (ADR 0076): every paper account at a glance, the master autonomy switch and
 * one switch per account. An account trades on its own only while both are on.
 */
export function OwnerConsoleV2() {
  const console_ = useOwnerConsole();
  const events = useAutonomyEvents();
  const setAutonomy = useSetAutonomy();
  const users = useOwnerUsers();
  const setHolder = useSetHolder();
  const [note, setNote] = useState("");

  if (console_.isPending) return <p className="dd-root dd-note">Loading accounts…</p>;
  if (console_.isError) {
    return (
      <div className="dd-root">
        <h1 className="dd-title">Accounts</h1>
        <p className="dd-note">Manage paper accounts, users and automation.</p>
        <button type="button" className="retryLoad" onClick={() => void console_.refetch()}>
          Retry loading accounts
        </button>
        <p className="dd-card dd-error" role="alert">
          {console_.error.message}
        </p>
      </div>
    );
  }
  const c = console_.data;
  const flip = (accountId: number | undefined, enabled: boolean) => {
    setAutonomy.mutate(
      { accountId, enabled, note: note.trim() || undefined },
      {
        onSuccess: () => {
          setNote("");
        },
      },
    );
  };

  return (
    <div className="dd-root">
      <header className="dd-header">
        <div>
          <h1 className="dd-title">Accounts</h1>
          <p className="dd-note">
            Every paper account and its autonomy. An autonomous account approves its own orders before 09:15
            IST and keeps its watchlist from the radar. Equity is the last end-of-day valuation.
          </p>
        </div>
      </header>

      <MasterSwitch
        console={c}
        busy={setAutonomy.isPending}
        onFlip={(on) => {
          flip(undefined, on);
        }}
      />

      <label className="oc-note">
        <span className="dd-label">Note for the next change (optional)</span>
        <input
          value={note}
          maxLength={500}
          onChange={(e) => {
            setNote(e.target.value);
          }}
          placeholder="why, for the change log"
        />
      </label>

      {setHolder.isError && (
        <p className="dd-card dd-error" role="alert">
          The holder was not changed: {setHolder.error.message}
        </p>
      )}
      {setAutonomy.isError && (
        <p className="dd-card dd-error" role="alert">
          The switch was not changed: {setAutonomy.error.message}
        </p>
      )}

      <section className="dd-card" aria-label="Paper accounts">
        <h2 className="dd-h2">Paper accounts</h2>
        {c.accounts.length === 0 ? (
          <p className="dd-note">No paper accounts yet.</p>
        ) : (
          <div className="oc-scroll">
            <table className="dd-table" aria-label="Paper accounts">
              <thead>
                <tr>
                  <th>Account</th>
                  <th>Screen</th>
                  <th>Equity</th>
                  <th>Return</th>
                  <th>Positions</th>
                  <th>Proposed</th>
                  <th>Approved</th>
                  <th>Watchlist</th>
                  <th>Holder</th>
                  <th>Status</th>
                  <th>Mode</th>
                  <th>
                    <span className="sr-only">Switch</span>
                  </th>
                </tr>
              </thead>
              <tbody>
                {c.accounts.map((a) => (
                  <AccountRow
                    key={a.id}
                    a={a}
                    masterOn={c.master.enabled}
                    busy={setAutonomy.isPending}
                    users={users.data ?? []}
                    allNames={new Map(c.accounts.map((x) => [x.id, x.name]))}
                    holderBusy={setHolder.isPending}
                    onFlip={(on) => {
                      flip(a.id, on);
                    }}
                    onHolder={(userId) => {
                      setHolder.mutate({ accountId: a.id, userId });
                    }}
                  />
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>

      <CloneAccountForm accounts={c.accounts.filter((a) => a.status !== "CLOSED")} />

      <ShadowAccounts rows={c.shadowAccounts} />

      <section className="dd-card" aria-label="Switch changes">
        <h2 className="dd-h2">Switch changes</h2>
        {events.isPending && <p className="dd-note">Loading…</p>}
        {events.isError && <p className="dd-error">The change log could not be loaded.</p>}
        {events.data?.length === 0 && <p className="dd-note">No changes yet. Everything starts off.</p>}
        {events.data && events.data.length > 0 && (
          <ol className="oc-events">
            {events.data.map((e) => (
              <EventLine key={e.id} e={e} accounts={c.accounts} />
            ))}
          </ol>
        )}
      </section>

      <OwnerUsersPanel />

      <Link className="workspaceLink" to="/v2/omega">
        Open Omega Research →
      </Link>

      <AuditSection />
    </div>
  );
}

/** Shadow accounts (ADR 0074), read-only: research forward tests, never orders or approvals. */
function ShadowAccounts({ rows }: { rows: ShadowRow[] }) {
  return (
    <section className="dd-card" aria-label="Shadow accounts">
      <h2 className="dd-h2">Shadow accounts</h2>
      <p className="dd-note">
        Research only: each replays one frozen strategy setting without approval and places no orders.
        Read-only here; they never count as approval for a strategy.
      </p>
      {rows.length === 0 ? (
        <p className="dd-note">No shadow accounts.</p>
      ) : (
        <div className="oc-scroll">
          <table className="dd-table" aria-label="Shadow accounts">
            <thead>
              <tr>
                <th>Account</th>
                <th>Strategy</th>
                <th>Equity</th>
                <th>Return</th>
                <th>Trades</th>
                <th>Drift</th>
                <th>State</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((s) => (
                <tr key={s.id}>
                  <th scope="row" title={s.hypothesis ?? undefined}>
                    {s.name}
                    <div className="dd-muted">since {s.startedOn}</div>
                  </th>
                  <td>
                    {s.strategyId} {s.strategyVersion}
                  </td>
                  <td title={s.equitySession ? `booked to ${s.equitySession}` : "no session booked yet"}>
                    {formatPrice(s.equity)}
                  </td>
                  <td className={s.returnPct > 0 ? "dd-up" : s.returnPct < 0 ? "dd-down" : undefined}>
                    {formatSigned(s.returnPct)}
                  </td>
                  <td>{s.trades}</td>
                  <td className={s.drift > 0 ? "dd-warn" : undefined}>{s.drift}</td>
                  <td>{s.active ? "running" : "stopped"}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}

function MasterSwitch(props: { console: OwnerConsole; busy: boolean; onFlip: (on: boolean) => void }) {
  const m = props.console.master;
  const autonomous = props.console.accounts.filter((a) => a.autonomous).length;
  return (
    <section className={clsx("dd-card oc-master", m.enabled && "oc-master-on")} aria-label="Master switch">
      <div>
        <h2 className="dd-h2">Autonomous paper trading: {m.enabled ? "ON" : "OFF"}</h2>
        <p className="dd-note">
          {m.enabled
            ? autonomous === 1
              ? "1 account is trading on its own."
              : `${formatInt(autonomous)} accounts are trading on their own.`
            : "No account trades on its own while this is off, whatever its own switch says."}{" "}
          Last changed {when(m.changedAt)} by {m.changedBy}
          {m.note ? ` (${m.note})` : ""}.
        </p>
      </div>
      <button
        type="button"
        className={clsx("oc-switch", m.enabled && "oc-switch-on")}
        role="switch"
        aria-checked={m.enabled}
        aria-label="Master autonomy switch"
        disabled={props.busy}
        onClick={() => {
          props.onFlip(!m.enabled);
        }}
      >
        {m.enabled ? "Turn off" : "Turn on"}
      </button>
    </section>
  );
}

function AccountRow(props: {
  a: OwnerAccountRow;
  masterOn: boolean;
  busy: boolean;
  users: OwnerUser[];
  holderBusy: boolean;
  allNames: Map<number, string>;
  onFlip: (on: boolean) => void;
  onHolder: (userId: number | null) => void;
}) {
  const a = props.a;
  // ADR 0079: account switches are locked off while the platform switch is off.
  const locked = !props.masterOn && !a.autonomySwitch;
  const mode = a.autonomous
    ? { text: "Autonomous", tone: "oc-mode-auto" }
    : a.autonomySwitch
      ? { text: "On, master off", tone: "oc-mode-wait" }
      : { text: "Approval", tone: "oc-mode-manual" };
  return (
    <tr>
      <th scope="row">
        <Link className="pt-symbol" to="/v2/paper" search={{ account: a.id }}>
          {a.name}
        </Link>
        <div className="dd-muted">since {a.startedOn}</div>
        {a.clonedFrom !== null && (
          <div className="dd-muted">
            cloned from {props.allNames.get(a.clonedFrom) ?? `#${String(a.clonedFrom)}`}
          </div>
        )}
      </th>
      <td>{a.screen}</td>
      <td title={a.equitySession ? `valued at the ${a.equitySession} close` : "no valuation yet"}>
        {formatPrice(a.equity)}
      </td>
      <td className={a.returnPct > 0 ? "dd-up" : a.returnPct < 0 ? "dd-down" : undefined}>
        {formatSigned(a.returnPct)}
      </td>
      <td>
        {a.positions} / {a.maxPositions}
      </td>
      <td className={a.proposed > 0 ? "dd-warn" : undefined}>{a.proposed}</td>
      <td>{a.approvedWaiting}</td>
      <td>{a.watchlist}</td>
      <td>
        <select
          className="oc-holder"
          aria-label={`Holder of ${a.name}`}
          value={a.holderUserId === null ? "" : String(a.holderUserId)}
          disabled={props.holderBusy}
          onChange={(e) => {
            props.onHolder(e.target.value === "" ? null : Number(e.target.value));
          }}
        >
          <option value="">Platform (owners)</option>
          {props.users
            .filter((u) => u.active || u.id === a.holderUserId)
            .map((u) => (
              <option key={u.id} value={u.id}>
                {u.displayName} ({u.username})
              </option>
            ))}
        </select>
      </td>
      <td>
        <AccountStatusControl accountId={a.id} name={a.name} status={a.status} />
        <Link
          className="dd-btn"
          to="/v2/operations"
          search={{ area: "settings", panel: "reset" }}
          aria-label={`Reset ${a.name}`}
        >
          Reset…
        </Link>
      </td>
      <td>
        <span className={clsx("oc-mode", mode.tone)}>{mode.text}</span>
      </td>
      <td>
        <button
          type="button"
          className={clsx("oc-switch oc-switch-small", a.autonomySwitch && "oc-switch-on")}
          role="switch"
          aria-checked={a.autonomySwitch}
          aria-label={`Autonomy for ${a.name}`}
          disabled={props.busy || a.status !== "ACTIVE" || locked}
          title={locked ? "Locked while the platform switch is off" : undefined}
          onClick={() => {
            props.onFlip(!a.autonomySwitch);
          }}
        >
          {a.autonomySwitch ? "On" : "Off"}
        </button>
      </td>
    </tr>
  );
}

function EventLine(props: { e: AutonomyEvent; accounts: OwnerAccountRow[] }) {
  const e = props.e;
  const target =
    e.accountId === null
      ? "Master switch"
      : (props.accounts.find((a) => a.id === e.accountId)?.name ?? `Account ${String(e.accountId)}`);
  return (
    <li>
      <span className="dd-muted">{when(e.changedAt)}</span> {target} turned <b>{e.enabled ? "on" : "off"}</b>{" "}
      by {e.changedBy}
      {e.note ? <span className="dd-muted"> — {e.note}</span> : null}
    </li>
  );
}

function when(iso: string): string {
  const d = new Date(iso);
  return `${istDayMonth(d)} ${istHm(d)} IST`;
}

/** The append-only audit log (ADR 0079), newest first. */
function AuditSection() {
  const audit = useOwnerAudit(100);
  return (
    <section className="dd-card" aria-label="Audit log">
      <h2 className="dd-h2">Audit log</h2>
      <p className="dd-note">
        Sign-ins, user changes, decisions, switches and holders. Rows are never edited.
      </p>
      {audit.isPending && <p className="dd-note">Loading…</p>}
      {audit.isError && <p className="dd-error">The audit log could not be loaded.</p>}
      {audit.data && <AuditTable entries={audit.data} label="Audit entries" />}
    </section>
  );
}
