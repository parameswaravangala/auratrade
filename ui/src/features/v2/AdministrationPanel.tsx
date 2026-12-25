import { clsx } from "clsx";
import { useState } from "react";
import { useCalendarCoverage, useJobsDashboard, useOwnerConsole } from "@/api/queries";
import type { BackfillView } from "@/api/schemas";
import {
  formatEntries,
  parseEntries,
  useBackfillAction,
  useBackfillPlan,
  useBackfillRequests,
  useCalendarPreview,
  useCalendarVersions,
  useImportCalendar,
  useReconciliation,
  useResetAction,
  useResetOperations,
  useResetPreview,
  useSetTrackB,
  useStartBackfill,
  useStartReset,
  useTrackB,
  type BackfillPlan,
  type BackfillRequest,
  type BackfillScope,
  type CalendarDraft,
  type ResetAction,
  type ResetOperation,
  type ResetPreview,
} from "./administration-api";
import { fmt, istWhen } from "./jobs-format";
import "./administration.css";

const inr = (n: number) => n.toLocaleString("en-IN", { minimumFractionDigits: 2, maximumFractionDigits: 2 });

/** The calendar day in India, days before today. */
const istDay = (daysAgo: number) =>
  new Date(Date.now() - daysAgo * 86_400_000).toLocaleDateString("en-CA", { timeZone: "Asia/Kolkata" });

/** One part of an Operations panel. The server checks the role and every preview again. */
function Part(props: { title: string; meta?: string; children: React.ReactNode }) {
  return (
    <section className="ops-part adm" aria-label={props.title}>
      <header>
        <h3>{props.title}</h3>
        {props.meta && <span className="oc-meta">{props.meta}</span>}
      </header>
      {props.children}
    </section>
  );
}

function Problem({ error }: { error: Error | null }) {
  return error ? (
    <p role="alert" className="oc-text-fail">
      {error.message}
    </p>
  ) : null;
}

function Notes({ items, tone }: { items: string[]; tone: "fail" | "warn" | "info" }) {
  if (items.length === 0) return null;
  return (
    <ul className={`adm-notes oc-text-${tone}`}>
      {items.map((n) => (
        <li key={n}>{n}</li>
      ))}
    </ul>
  );
}

// ------------------------------------------------------------------ transaction reset

const COUNTS: [string, string][] = [
  ["paper_order", "Orders"],
  ["paper_position", "Holdings"],
  ["paper_trade", "Trades"],
  ["paper_equity", "Equity days"],
];
const OTHER = (counts: Record<string, number>) =>
  Object.entries(counts)
    .filter(([k]) => !COUNTS.some(([c]) => c === k))
    .reduce((sum, [, n]) => sum + n, 0);

export function ResetAdmin() {
  const accounts = useOwnerConsole();
  const preview = useResetPreview();
  const [all, setAll] = useState(false);
  const [chosen, setChosen] = useState<number[]>([]);
  const change = (nextAll: boolean, ids: number[]) => {
    setAll(nextAll);
    setChosen(ids);
    preview.reset(); // a preview belongs to one exact scope
  };
  return (
    <>
      <Part title="Transaction reset" meta="Paper accounts only">
        <p className="oc-muted">
          Clears orders, holdings, trades, profit and loss and pending decisions, and restores the starting
          capital. Settings, strategies, market data and the audit log stay. A backup is always taken first,
          and the accounts stay on hold until you resume them.
        </p>
        <div className="adm-form">
          <label className="adm-check">
            <input
              type="radio"
              name="reset-scope"
              checked={all}
              onChange={() => {
                change(true, []);
              }}
            />
            All eligible accounts
          </label>
          <label className="adm-check">
            <input
              type="radio"
              name="reset-scope"
              checked={!all}
              onChange={() => {
                change(false, chosen);
              }}
            />
            Selected accounts
          </label>
          {!all &&
            accounts.data?.accounts.map((a) => (
              <label key={a.id} className="adm-check">
                <input
                  type="checkbox"
                  checked={chosen.includes(a.id)}
                  onChange={(e) => {
                    change(false, e.target.checked ? [...chosen, a.id] : chosen.filter((x) => x !== a.id));
                  }}
                />
                {a.name}
              </label>
            ))}
          <button
            type="button"
            className="oc-btn"
            disabled={preview.isPending || (!all && chosen.length === 0)}
            onClick={() => {
              preview.mutate({ all, accountIds: chosen });
            }}
          >
            {preview.isPending ? "Counting…" : "Preview impact"}
          </button>
        </div>
        <Problem error={accounts.error ?? preview.error} />
        {preview.data && (
          <ResetConfirm
            key={preview.data.digest}
            p={preview.data}
            scope={{ all, accountIds: all ? [] : chosen }}
            done={() => {
              preview.reset();
            }}
          />
        )}
      </Part>
      <ResetOperations />
    </>
  );
}

function ResetConfirm(props: {
  p: ResetPreview;
  scope: { all: boolean; accountIds: number[] };
  done: () => void;
}) {
  const { p, scope, done } = props;
  const start = useStartReset();
  // One id per preview, so a double click or a repeated request starts one reset only.
  const [requestId] = useState(() => crypto.randomUUID());
  const [reason, setReason] = useState("");
  const [typed, setTyped] = useState("");
  const [password, setPassword] = useState("");
  const ready = p.blockers.length === 0 && p.accountIds.length > 0;
  return (
    <>
      <div className="adm-scroll">
        <table className="adm-table" aria-label="Reset impact">
          <thead>
            <tr>
              <th>Account</th>
              {COUNTS.map(([k, label]) => (
                <th key={k} className="adm-num">
                  {label}
                </th>
              ))}
              <th className="adm-num">Other rows</th>
              <th className="adm-num">Cash now</th>
              <th className="adm-num">Cash after</th>
              <th>Restarts on</th>
              <th>Included</th>
            </tr>
          </thead>
          <tbody>
            {p.accounts.map((a) => (
              <tr key={a.accountId}>
                <td>
                  {a.name} <span className="oc-muted">#{a.accountId}</span>
                </td>
                {COUNTS.map(([k]) => (
                  <td key={k} className="adm-num">
                    {fmt(a.counts[k] ?? 0)}
                  </td>
                ))}
                <td className="adm-num">{fmt(OTHER(a.counts))}</td>
                <td className="adm-num">{inr(a.cash)}</td>
                <td className="adm-num">{inr(a.excluded ? a.cash : a.startingCapital)}</td>
                <td>{a.excluded ? "—" : (a.restartsOn ?? "—")}</td>
                <td className={a.excluded ? "oc-text-warn" : undefined}>
                  {a.excluded ? `No: ${a.excluded}` : `Yes${a.autonomyOn ? "; autonomy is turned off" : ""}`}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <Notes items={p.blockers} tone="fail" />
      {ready && (
        <form
          className="adm-form"
          aria-label="Confirm reset"
          autoComplete="off"
          onSubmit={(e) => {
            e.preventDefault();
            start.mutate(
              { ...scope, requestId, digest: p.digest, confirmation: typed, reason: reason.trim(), password },
              {
                onSuccess: done,
                onSettled: () => {
                  setPassword("");
                },
              },
            );
          }}
        >
          <p className="adm-wide oc-muted">Backup folder on the server: {p.backupDirectory}</p>
          <label>
            Reason
            <input
              value={reason}
              maxLength={500}
              onChange={(e) => {
                setReason(e.target.value);
              }}
            />
          </label>
          <label>
            Type {p.confirmation}
            <input
              value={typed}
              onChange={(e) => {
                setTyped(e.target.value);
              }}
            />
          </label>
          <label>
            Your password
            <input
              type="password"
              autoComplete="current-password"
              value={password}
              onChange={(e) => {
                setPassword(e.target.value);
              }}
            />
          </label>
          <button
            type="submit"
            className="oc-btn"
            disabled={start.isPending || !reason.trim() || typed !== p.confirmation || !password}
          >
            {start.isPending
              ? "Starting…"
              : `Back up and reset ${String(p.accountIds.length)} account${p.accountIds.length === 1 ? "" : "s"}`}
          </button>
        </form>
      )}
      <Problem error={start.error} />
    </>
  );
}

const ACTION: Record<ResetAction, string> = {
  resume: "Resume accounts",
  retry: "Continue",
  restore: "Restore backup",
  release: "Release hold",
};
const RESET_STATUS: Record<string, string> = {
  RUNNING: "Running",
  AWAITING_RESUME: "Reset and checked; waiting for you to resume",
  FAILED: "Stopped safely; accounts on hold",
  RESUMED: "Finished; accounts resumed",
  RESTORED: "Backup restored; accounts on hold",
  RELEASED: "Closed; hold released",
};

function ResetOperations() {
  const q = useResetOperations();
  return (
    <Part title="Reset operations" meta="Newest first">
      <Problem error={q.error} />
      {q.data?.length === 0 && <p className="oc-muted">No reset has been run.</p>}
      {q.data?.map((o) => (
        <ResetRow key={o.id} o={o} />
      ))}
    </Part>
  );
}

function ResetRow({ o }: { o: ResetOperation }) {
  const act = useResetAction();
  const [password, setPassword] = useState("");
  return (
    <article className="oc-alert" aria-label={`Reset ${String(o.id)}`}>
      <strong>
        #{o.id} · {RESET_STATUS[o.status] ?? o.status}
        {o.status === "RUNNING" && ` (${o.phase.toLowerCase()})`}
      </strong>
      <div className="oc-muted">
        Accounts {o.accountIds.join(", ")} · {o.requestedBy} · {istWhen(o.createdAt)} · {o.reason}
      </div>
      {o.detail && <div className="oc-text-warn">{o.detail}</div>}
      {o.reconciliation && (
        <div>
          Reconciliation:{" "}
          {o.reconciliation.matched === true ? "balances and counts match" : "does not match; see the detail"}
        </div>
      )}
      {o.backupFile && (
        <div className="adm-hash oc-muted">
          Backup {o.backupFile} · SHA-256 {o.backupSha256}
        </div>
      )}
      <div className="adm-form">
        {o.actions.includes("restore") && (
          <label>
            Password to restore #{o.id}
            <input
              type="password"
              autoComplete="current-password"
              value={password}
              onChange={(e) => {
                setPassword(e.target.value);
              }}
            />
          </label>
        )}
        {o.actions.map((a) => (
          <button
            key={a}
            type="button"
            className={clsx("oc-btn", a !== "resume" && "oc-btn-quiet")}
            disabled={act.isPending || (a === "restore" && !password)}
            onClick={() => {
              act.mutate(a === "restore" ? { id: o.id, action: a, password } : { id: o.id, action: a });
              setPassword("");
            }}
          >
            {ACTION[a]}
          </button>
        ))}
      </div>
      <Problem error={act.error} />
    </article>
  );
}

// ------------------------------------------------------------------ backfill

export function BackfillAdmin() {
  const plan = useBackfillPlan();
  const start = useStartBackfill();
  const [scope, setScope] = useState<BackfillScope>(() => ({
    interval: "DAY",
    from: istDay(30),
    to: istDay(1),
    series: ["EQ"],
    symbols: [],
    includeLeading: false,
    retryUnrecovered: false,
    includePartial: false,
  }));
  const [symbols, setSymbols] = useState("");
  const change = (next: Partial<BackfillScope>) => {
    setScope({ ...scope, ...next });
    plan.reset();
    start.reset();
  };
  const flag = (key: "includeLeading" | "retryUnrecovered" | "includePartial", label: string) => (
    <label className="adm-check">
      <input
        type="checkbox"
        checked={scope[key]}
        onChange={(e) => {
          change({ [key]: e.target.checked });
        }}
      />
      {label}
    </label>
  );
  return (
    <>
      <Part title="Candle coverage" meta="Expected sessions from the exchange calendar">
        <form
          className="adm-form"
          aria-label="Coverage scope"
          onSubmit={(e) => {
            e.preventDefault();
            plan.mutate(scope);
          }}
        >
          <label>
            Timeframe
            <select
              value={scope.interval}
              onChange={(e) => {
                const minutes = e.target.value === "MINUTE_1";
                change({ interval: minutes ? "MINUTE_1" : "DAY", from: istDay(minutes ? 7 : 30) });
              }}
            >
              <option value="DAY">Daily</option>
              <option value="MINUTE_1">1 minute</option>
            </select>
          </label>
          <label>
            From
            <input
              type="date"
              required
              value={scope.from}
              onChange={(e) => {
                change({ from: e.target.value });
              }}
            />
          </label>
          <label>
            To
            <input
              type="date"
              required
              value={scope.to}
              onChange={(e) => {
                change({ to: e.target.value });
              }}
            />
          </label>
          <label>
            Symbols (empty = all EQ shares)
            <input
              value={symbols}
              placeholder="comma separated"
              onChange={(e) => {
                setSymbols(e.target.value);
                change({ symbols: e.target.value.split(/[\s,]+/).filter(Boolean) });
              }}
            />
          </label>
          {flag("includeLeading", "Days before a share's first candle")}
          {flag("retryUnrecovered", "Ask again for gaps the provider could not fill")}
          {scope.interval === "MINUTE_1" && flag("includePartial", "Complete partly stored days")}
          <button type="submit" className="oc-btn" disabled={plan.isPending}>
            {plan.isPending ? "Checking…" : "Check coverage"}
          </button>
        </form>
        <Problem error={plan.error} />
        {plan.data && (
          <BackfillResult
            p={plan.data}
            pending={start.isPending}
            onStart={(digest) => {
              start.mutate(
                { scope, digest },
                {
                  onSuccess: () => {
                    plan.reset();
                  },
                },
              );
            }}
          />
        )}
        <Problem error={start.error} />
        {start.isSuccess && (
          <p role="status" className="oc-text-ok">
            Queued {start.data.length} backfill request{start.data.length === 1 ? "" : "s"}.
          </p>
        )}
      </Part>
      <BackfillRequests />
    </>
  );
}

function BackfillResult(props: { p: BackfillPlan; pending: boolean; onStart: (digest: string) => void }) {
  const { p, pending, onStart } = props;
  const t = p.coverage.totals;
  const unit = "share-days";
  const gaps = p.coverage.days.filter((d) => d.missing > 0 || d.unrecovered > 0);
  return (
    <>
      <dl className="oc-facts" aria-label="Coverage totals">
        <dt>Scope</dt>
        <dd>
          {fmt(t.instruments)} shares, {fmt(t.sessions)} sessions, provider {p.coverage.provider}
        </dd>
        <dt>Stored</dt>
        <dd>
          {fmt(t.stored)} of {fmt(t.expected)} {unit}
        </dd>
        <dt>Missing</dt>
        <dd className={t.missing > 0 ? "oc-text-warn" : "oc-text-ok"}>
          {fmt(t.missing)} in {fmt(t.instrumentsWithGaps)} shares
        </dd>
        <dt>Before first candle</dt>
        <dd>{fmt(t.leading)}</dd>
        <dt>Provider has no candle</dt>
        <dd>{fmt(t.unrecovered)}</dd>
        {p.coverage.barsPerSession !== null && (
          <>
            <dt>Partly stored days</dt>
            <dd>
              {fmt(t.partial)} (a full session has {p.coverage.barsPerSession} candles)
            </dd>
          </>
        )}
        <dt>Dry run</dt>
        <dd>
          {fmt(p.providerCalls)} provider calls in {p.requests.length} request
          {p.requests.length === 1 ? "" : "s"}, about {p.estimatedNights} run window
          {p.estimatedNights === 1 ? "" : "s"}
        </dd>
        <dt>Provider limits</dt>
        <dd>
          {p.limits.callsPerMinute}/min, {fmt(p.limits.callsPer30Minutes)}/30 min; backfills use{" "}
          {p.limits.bulkSharePercent}% · {p.limits.hours}
        </dd>
      </dl>
      <Notes items={p.coverage.notes} tone="info" />
      <Notes items={p.warnings} tone="warn" />
      <Notes items={p.blockers} tone="fail" />
      {gaps.length > 0 && (
        <div className="adm-scroll">
          <table className="adm-table" aria-label="Sessions with gaps">
            <thead>
              <tr>
                <th>Session</th>
                <th className="adm-num">Expected</th>
                <th className="adm-num">Stored</th>
                <th className="adm-num">Missing</th>
                <th className="adm-num">Not available</th>
              </tr>
            </thead>
            <tbody>
              {gaps.map((d) => (
                <tr key={d.date}>
                  <td>
                    {d.date} {d.special && <span className="oc-muted">special session</span>}
                  </td>
                  <td className="adm-num">{fmt(d.expected)}</td>
                  <td className="adm-num">{fmt(d.stored)}</td>
                  <td className="adm-num">{fmt(d.missing)}</td>
                  <td className="adm-num">{fmt(d.unrecovered)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {p.coverage.shares.length > 0 && (
        <div className="adm-scroll">
          <table className="adm-table" aria-label="Shares with gaps">
            <thead>
              <tr>
                <th>Share</th>
                <th className="adm-num">Missing</th>
                <th className="adm-num">Not available</th>
                <th>First candle</th>
                <th>Missing ranges</th>
              </tr>
            </thead>
            <tbody>
              {p.coverage.shares.map((s) => (
                <tr key={s.instrumentId}>
                  <td>{s.symbol}</td>
                  <td className="adm-num">{fmt(s.missing)}</td>
                  <td className="adm-num">{fmt(s.unrecovered)}</td>
                  <td>{s.firstStored ?? "none"}</td>
                  <td>
                    {s.missingRanges
                      .map((r) => (r.from === r.to ? r.from : `${r.from} to ${r.to}`))
                      .join(", ") || "—"}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          {p.coverage.sharesTruncated && (
            <p className="oc-muted">Only the shares with the most gaps are listed.</p>
          )}
        </div>
      )}
      <button
        type="button"
        className="oc-btn"
        disabled={pending || p.blockers.length > 0}
        onClick={() => {
          onStart(p.digest);
        }}
      >
        {pending ? "Queueing…" : `Start backfill (${fmt(p.providerCalls)} calls)`}
      </button>
    </>
  );
}

/** Where an open request stands in the queue, when the server can tell. */
function Finish({ item }: { item: BackfillView | undefined }) {
  if (!item) return null;
  return (
    <div className="oc-muted">
      {item.queuePosition !== null && `Number ${String(item.queuePosition)} in the queue · `}
      {item.estimatedFinish ? `finish about ${istWhen(item.estimatedFinish)}` : "no estimate"} ·{" "}
      {fmt(item.finishedLastHour)} done in the last hour
    </div>
  );
}

/** What went wrong, in words; the provider's own text stays one click away. */
function Failures({ failed, texts }: { failed: number; texts: string[] }) {
  if (texts.length === 0) return <>—</>;
  const why = (text: string) =>
    text.includes("missing requested daily history")
      ? "No price was available for the day"
      : /HTTP 4\d\d/.test(text)
        ? "The provider refused the request"
        : "Another problem";
  const groups = new Map<string, string[]>();
  for (const text of texts) {
    const share = text.split(":", 1)[0] ?? text;
    groups.set(why(text), [...(groups.get(why(text)) ?? []), share]);
  }
  return (
    <>
      {[...groups].map(([reason, shares]) => (
        <div key={reason}>
          {reason}: {shares.join(", ")}
        </div>
      ))}
      {failed > texts.length && <div className="oc-muted">and {fmt(failed - texts.length)} more</div>}
      <details>
        <summary>Technical text</summary>
        <div className="oc-muted oc-wrap">{texts.join("; ")}</div>
      </details>
    </>
  );
}

function BackfillRequests() {
  const q = useBackfillRequests();
  const act = useBackfillAction();
  const [open, setOpen] = useState<number | null>(null);
  const check = useReconciliation(open);
  const queue = useJobsDashboard().data?.backfills.open;
  const live = (b: BackfillRequest) => b.pending > 0 && b.status !== "CANCELLED";
  return (
    <Part title="Backfill requests" meta="Newest first">
      <Problem error={q.error ?? act.error} />
      {q.data?.length === 0 && <p className="oc-muted">No backfill has been requested.</p>}
      {q.data && q.data.length > 0 && (
        <div className="adm-scroll">
          <table className="adm-table">
            <thead>
              <tr>
                <th>Request</th>
                <th>Status</th>
                <th>Progress</th>
                <th className="adm-num">Candles stored</th>
                <th>Problems</th>
                <th>Actions</th>
              </tr>
            </thead>
            <tbody>
              {q.data.map((b) => {
                const total = b.pending + b.done + b.failed;
                return (
                  <tr key={b.id}>
                    <td>
                      #{b.id} {b.interval} {b.from} to {b.to} <span className="oc-muted">{b.source}</span>
                    </td>
                    <td>{b.status}</td>
                    <td>
                      <progress max={Math.max(total, 1)} value={b.done + b.failed} /> {fmt(b.done)} done,{" "}
                      {fmt(b.failed)} failed, {fmt(b.pending)} left
                      <Finish item={queue?.find((x) => x.id === b.id)} />
                    </td>
                    <td className="adm-num">{fmt(b.candlesStored)}</td>
                    <td>
                      <Failures failed={b.failed} texts={b.firstFailures} />
                    </td>
                    <td>
                      {live(b) && (
                        <button
                          type="button"
                          className="oc-btn oc-btn-quiet"
                          disabled={act.isPending}
                          aria-label={`Cancel backfill ${String(b.id)}`}
                          onClick={() => {
                            if (window.confirm(`Cancel backfill #${b.id}? Items not done yet are skipped.`))
                              act.mutate({ id: b.id, action: "cancel" });
                          }}
                        >
                          Cancel
                        </button>
                      )}
                      {b.failed > 0 && (
                        <button
                          type="button"
                          className="oc-btn oc-btn-quiet"
                          disabled={act.isPending}
                          aria-label={`Retry backfill ${String(b.id)}`}
                          onClick={() => {
                            act.mutate({ id: b.id, action: "retry" });
                          }}
                        >
                          Retry failed
                        </button>
                      )}
                      <button
                        type="button"
                        className="oc-btn oc-btn-quiet"
                        aria-label={`Reconcile backfill ${String(b.id)}`}
                        onClick={() => {
                          setOpen(b.id);
                        }}
                      >
                        Reconcile
                      </button>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
      <Problem error={check.error} />
      {check.data && (
        <p role="status">
          Request #{check.data.requestId}: wanted {fmt(check.data.wanted)} share-days, now stored{" "}
          {fmt(check.data.nowStored)}, provider has none for {fmt(check.data.unrecovered)}, still open{" "}
          {fmt(check.data.outstanding)}.
          {check.data.errors.length > 0 && ` Errors: ${check.data.errors.join("; ")}`}
        </p>
      )}
    </Part>
  );
}

// ------------------------------------------------------------------ calendar

async function base64(file: File): Promise<string> {
  const bytes = new Uint8Array(await file.arrayBuffer());
  let binary = "";
  for (let i = 0; i < bytes.length; i += 8192) binary += String.fromCharCode(...bytes.subarray(i, i + 8192));
  return btoa(binary);
}

export function CalendarAdmin() {
  const [importing, setImporting] = useState(false);
  const coverage = useCalendarCoverage();
  const versions = useCalendarVersions();
  const preview = useCalendarPreview();
  const importIt = useImportCalendar();
  const [draft, setDraft] = useState<CalendarDraft>(() => ({
    year: Number(istDay(0).slice(0, 4)) + 1,
    segment: "CM",
    timezone: "Asia/Kolkata",
    sourceUrl: "",
    circularId: "",
    circularDate: "",
    documentName: "",
    document: "",
    note: "",
    entries: [],
  }));
  const [rows, setRows] = useState("");
  const [attested, setAttested] = useState(false);
  const [sent, setSent] = useState<CalendarDraft | null>(null);
  const parsed = parseEntries(rows);
  const change = (next: Partial<CalendarDraft>) => {
    setDraft((d) => ({ ...d, ...next })); // the PDF is read while other fields may change
    setAttested(false);
    preview.reset();
    importIt.reset();
  };
  const field = (
    key: "sourceUrl" | "circularId" | "circularDate" | "note",
    label: string,
    type = "text",
    placeholder = "",
  ) => (
    <label>
      {label}
      <input
        type={type}
        required
        placeholder={placeholder}
        value={draft[key]}
        onChange={(e) => {
          change({ [key]: e.target.value });
        }}
      />
    </label>
  );
  const p = preview.data;
  return (
    <>
      <Part title="Imported circulars" meta="NSE cash segment · Asia/Kolkata">
        <p className="oc-muted">
          Years up to 2026 are the verified file in the application. Imports add to it and cannot change a
          past session.
        </p>
        <Problem error={versions.error} />
        {versions.data?.length === 0 && <p className="oc-muted">No circular has been imported.</p>}
        {versions.data?.map((v) => (
          <details key={v.id}>
            <summary>
              {v.year} version {v.version}: {v.circularId} of {v.circularDate}, imported by {v.importedBy},{" "}
              {istWhen(v.importedAt)}
            </summary>
            <p>
              Source: <span className="adm-hash">{v.sourceUrl}</span>
              <br />
              {v.documentName} · SHA-256 <span className="adm-hash">{v.documentSha256}</span>
              <br />
              {v.note}
            </p>
            <pre className="adm-hash">{formatEntries(v.entries)}</pre>
            <button
              type="button"
              className="oc-btn oc-btn-quiet"
              onClick={() => {
                change({ year: v.year });
                setRows(formatEntries(v.entries));
                setImporting(true);
              }}
            >
              Amend from this version
            </button>
          </details>
        ))}
      </Part>
      <details
        className="ops-more"
        open={importing}
        onToggle={(e) => {
          setImporting(e.currentTarget.open);
        }}
      >
        <summary>Import a new year or a correction</summary>
        <Part title="Import an NSE circular" meta="Official source only">
          <form
            className="adm-form"
            aria-label="Calendar import"
            onSubmit={(e) => {
              e.preventDefault();
              const full = { ...draft, entries: parsed.entries };
              setSent(full);
              preview.mutate(full);
            }}
          >
            <label>
              Year
              <input
                type="number"
                required
                value={draft.year}
                onChange={(e) => {
                  change({ year: Number(e.target.value) });
                }}
              />
            </label>
            {field("sourceUrl", "Address on nseindia.com", "url", "https://nsearchives.nseindia.com/…")}
            {field("circularId", "Circular number")}
            {field("circularDate", "Circular date", "date")}
            <label>
              Circular PDF
              <input
                type="file"
                accept="application/pdf"
                onChange={(e) => {
                  const file = e.target.files?.[0];
                  if (!file) {
                    change({ documentName: "", document: "" });
                    return;
                  }
                  void base64(file).then((document) => {
                    change({ documentName: file.name, document });
                  });
                }}
              />
            </label>
            {field("note", "Note")}
            <label className="adm-wide">
              Holidays and announced special sessions, one per line
              <textarea
                value={rows}
                placeholder={"YYYY-MM-DD, HOLIDAY, name\nYYYY-MM-DD, SPECIAL, name, HH:MM, HH:MM"}
                onChange={(e) => {
                  setRows(e.target.value);
                  change({});
                }}
              />
            </label>
            <button
              type="submit"
              className="oc-btn"
              disabled={
                preview.isPending ||
                !draft.document ||
                parsed.entries.length === 0 ||
                parsed.problems.length > 0
              }
            >
              {preview.isPending ? "Checking…" : "Check and compare"}
            </button>
          </form>
          <Notes items={parsed.problems} tone="fail" />
          <Problem error={preview.error} />
          {p && (
            <>
              <p>
                {p.unchanged
                  ? "This matches the calendar in use; nothing would change."
                  : `${String(p.year)} version ${String(p.nextVersion)}: ${fmt(p.tradingDaysAfter)} trading days (now ${fmt(p.tradingDaysBefore)}).`}{" "}
                {p.documentSha256 && (
                  <span className="adm-hash oc-muted">PDF SHA-256 {p.documentSha256}</span>
                )}
              </p>
              <Notes items={p.errors} tone="fail" />
              <Notes items={p.warnings} tone="warn" />
              {p.changes.length > 0 && (
                <div className="adm-scroll">
                  <table className="adm-table" aria-label="Calendar changes">
                    <thead>
                      <tr>
                        <th>Day</th>
                        <th>Change</th>
                        <th>Now</th>
                        <th>After</th>
                      </tr>
                    </thead>
                    <tbody>
                      {p.changes.map((c) => (
                        <tr key={c.day}>
                          <td>{c.day}</td>
                          <td>{c.change}</td>
                          <td>{c.before ?? "—"}</td>
                          <td>{c.after ?? "—"}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
              {p.errors.length === 0 && !p.unchanged && p.digest !== null && (
                <div className="adm-form">
                  <label className="adm-check">
                    <input
                      type="checkbox"
                      checked={attested}
                      onChange={(e) => {
                        setAttested(e.target.checked);
                      }}
                    />
                    I compared every row with the official NSE circular
                  </label>
                  <button
                    type="button"
                    className="oc-btn"
                    disabled={!attested || importIt.isPending || sent === null}
                    onClick={() => {
                      if (sent && p.digest)
                        importIt.mutate(
                          { draft: sent, digest: p.digest, attested },
                          {
                            onSuccess: () => {
                              preview.reset();
                              void coverage.refetch();
                            },
                          },
                        );
                    }}
                  >
                    {importIt.isPending ? "Importing…" : `Import ${String(p.year)} calendar`}
                  </button>
                </div>
              )}
            </>
          )}
          <Problem error={importIt.error} />
          {importIt.isSuccess && (
            <p role="status" className="oc-text-ok">
              {importIt.data.year} version {importIt.data.version} is in use.
            </p>
          )}
        </Part>
      </details>
    </>
  );
}

// ------------------------------------------------------------------ Track B

export function TrackBAdmin() {
  const q = useTrackB();
  const accounts = useOwnerConsole();
  const set = useSetTrackB();
  const [account, setAccount] = useState("");
  const [note, setNote] = useState("");
  const on = q.data?.activation?.active ? q.data.activation : null;
  return (
    <>
      <Part title="Track B paper activation" meta="Operational research, not qualified">
        <p className="oc-muted">
          Omega&apos;s Track B may propose paper trades on one account you choose. The account&apos;s own risk
          rules size and refuse them, and each needs a decision before the open. No real orders.
        </p>
        <Problem error={q.error ?? set.error} />
        {q.data && (
          <p>
            {on
              ? `On for ${on.account} since ${istWhen(on.at)} (${on.by}: ${on.note}).`
              : "Off: proposals are kept as research only."}
          </p>
        )}
        {q.data && (
          <form
            className="adm-form"
            aria-label="Track B switch"
            onSubmit={(e) => {
              e.preventDefault();
              set.mutate(
                { accountId: on ? on.accountId : Number(account), active: !on, note: note.trim() },
                {
                  onSuccess: () => {
                    setNote("");
                  },
                },
              );
            }}
          >
            {!on && (
              <label>
                Paper account
                <select
                  value={account}
                  onChange={(e) => {
                    setAccount(e.target.value);
                  }}
                >
                  <option value="">Choose…</option>
                  {accounts.data?.accounts.map((a) => (
                    <option key={a.id} value={a.id}>
                      {a.name}
                    </option>
                  ))}
                </select>
              </label>
            )}
            <label>
              Note for the audit log
              <input
                value={note}
                maxLength={500}
                onChange={(e) => {
                  setNote(e.target.value);
                }}
              />
            </label>
            <button
              type="submit"
              className="oc-btn"
              disabled={set.isPending || !note.trim() || (!on && !account)}
            >
              {on ? "Turn off" : "Activate"}
            </button>
          </form>
        )}
      </Part>
      <Part title="Daily top-10 forecasts" meta="Frozen by 09:00 IST · research only">
        {q.data?.forecasts.length === 0 && (
          <p className="oc-muted">No forecast has been received from Omega.</p>
        )}
        {q.data && q.data.forecasts.length > 0 && (
          <div className="adm-scroll">
            <table className="adm-table">
              <thead>
                <tr>
                  <th>Session</th>
                  <th>Status</th>
                  <th>Received by 09:00</th>
                  <th>Picks, best first</th>
                  <th>Hits</th>
                  <th>Actual top 10</th>
                </tr>
              </thead>
              <tbody>
                {q.data.forecasts.map((f) => (
                  <tr key={f.session}>
                    <td>{f.session}</td>
                    <td>
                      {f.status} <span className="oc-muted">{f.reason}</span>
                    </td>
                    <td className={f.provenInTime ? undefined : "oc-text-warn"}>
                      {f.provenInTime ? "yes" : "not proven"} ({istWhen(f.receivedAt)})
                    </td>
                    <td>{f.picks.join(", ") || "none"}</td>
                    <td>{f.hits === null ? "not scored" : `${String(f.hits)} of 10`}</td>
                    <td>{f.top.join(", ") || "—"}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Part>
    </>
  );
}
