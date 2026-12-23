import { useInstrumentInterest } from "@/features/realtime/realtime-context";
import { RealtimePriceLabel } from "@/features/realtime/RealtimePriceLabel";
import { LivePrice } from "@/features/realtime/TodayChange";
import { useRealtimePrice } from "@/features/realtime/realtime-context";
import { liveTotals } from "./live-totals";
import { AuditTable } from "./AuditTable";
import { AccountAutonomyToggle } from "./AccountAutonomyToggle";
import { AccountStatusControl } from "./AccountStatusControl";
import { AccountSettingsPanel } from "./AccountSettingsPanel";
import "./owner-console-v2.css";
import { getRouteApi, Link } from "@tanstack/react-router";
import clsx from "clsx";
import { useMemo, useState, type ReactNode } from "react";
import {
  useAccountHistory,
  useDecisionBrief,
  usePaperAccount,
  usePaperAccounts,
  usePaperLiveValuation,
  usePaperOrders,
  usePaperSignalSnapshots,
  usePaperPerformance,
  usePaperTrades,
  useRemoveFromWatchlist,
  useWatchlist,
} from "@/api/queries";
import type { PaperAccount, PaperPerformance, WatchlistRow } from "@/api/schemas";
import { formatInt, formatPrice } from "@/lib/format";
import { ORDER_REASON, STATUS_TONE } from "@/lib/paper";
import { label, screenTitle } from "@/lib/playbook";
import { istDayMonth, istHm } from "@/lib/time";
import { pickAccount } from "@/features/paper/account";
import { AccountPicker } from "@/features/paper/AccountPicker";
import { PaperSignalEvidence } from "@/features/paper/PaperSignalEvidence";
import { EquityVsNiftyChart } from "./EquityVsNiftyChart";
import { PaperBuyButton } from "./PaperBuyButton";
import { PaperActivity } from "./PaperActivity";
import "./decision-desk-v2.css";
import "./paper-trading-v2.css";
import "./watchlist-v2.css";

const route = getRouteApi("/v2-layout/v2/paper");

/** Whole rupees with the sign in front: "-₹611", "₹1,54,812". */
const rupees = (n: number | null | undefined) =>
  n === null || n === undefined ? "—" : `${n < 0 ? "-" : ""}₹${formatInt(Math.abs(Math.round(n)))}`;
const pct = (n: number | null | undefined, digits = 2) =>
  n === null || n === undefined ? "—" : `${n > 0 ? "+" : ""}${n.toFixed(digits)}%`;
const tone = (n: number | null | undefined) =>
  n === null || n === undefined || n === 0 ? undefined : n > 0 ? "dd-up" : "dd-down";

const STATUS_LABEL: Record<PaperPerformance["criteria"][number]["status"], string> = {
  MET: "met",
  IN_PROGRESS: "in progress",
  BEHIND: "behind",
  NOT_MET: "not met",
  NOT_MEASURED: "not measured",
};

const TABS = [
  "Holdings",
  "Watchlist",
  "Closed trades",
  "Orders",
  "Activity",
  "Signal evidence",
  "Rules",
] as const;
type Tab = (typeof TABS)[number];

/**
 * V2 Paper Trading (M2): how the paper account is doing against Nifty 50 and how far it is from its
 * go-live criteria (ADR 0005, B-046). Every number comes from Java (`/performance`, `/decision-brief`);
 * this screen only shows them. Decisions on proposals happen on the Decision Desk.
 */
export function PaperTradingV2() {
  const search = route.useSearch();
  const navigate = route.useNavigate();
  const accounts = usePaperAccounts();
  const account = pickAccount(accounts.data, search.account);
  const view = usePaperAccount(account?.id);
  const perf = usePaperPerformance(account?.id);
  const [tab, setTab] = useState<Tab>("Holdings");

  if (accounts.isPending) return <p className="dd-root dd-note">Loading paper accounts…</p>;
  if (accounts.isError)
    return (
      <div className="dd-root">
        <p className="dd-card dd-error" role="alert">
          Paper accounts could not be loaded: {accounts.error.message}. The paper API runs only in the dev
          profile.
        </p>
      </div>
    );
  if (!account)
    return (
      <div className="dd-root">
        <h1 className="dd-title">Paper Trading</h1>
        <p className="dd-card dd-note">
          No paper account yet. An account needs its go-live criteria written first (ADR 0005); open one with
          POST /api/v1/paper/accounts (dev profile).
        </p>
      </div>
    );

  const pending = view.data?.proposed.length ?? 0;
  const p = perf.data;

  return (
    <div className="dd-root">
      <header className="dd-header">
        <div>
          <h1 className="dd-title">Paper Trading</h1>
          <p className="dd-note">
            Paper only · no broker is connected · started {account.startedOn} with{" "}
            {rupees(account.initialCapital)}
          </p>
        </div>
        <div className="pt-header-actions">
          <AccountStatusControl accountId={account.id} name={account.name} status={account.status} />
          <AccountAutonomyToggle accountId={account.id} />
          <Link
            to="/v2/decision-desk"
            search={{ account: account.id }}
            className={clsx("pt-desk-link", pending > 0 && "pt-desk-link-pending")}
          >
            {pending > 0 ? `${String(pending)} order(s) to decide` : "Decision Desk"}
          </Link>
          <AccountPicker
            accounts={accounts.data}
            current={account}
            onSelect={(id) => void navigate({ search: { account: id } })}
          />
        </div>
      </header>

      {perf.isError && (
        <p className="dd-card dd-error" role="alert">
          Performance could not be loaded: {perf.error.message}
        </p>
      )}
      {!p ? (
        perf.isPending && <p className="dd-note">Loading performance…</p>
      ) : (
        <>
          <Summary perf={p} account={account} positions={view.data?.positions.length} />
          <div className="pt-grid">
            <section className="dd-card" aria-label="Equity against Nifty 50">
              <h2 className="dd-h2">
                Equity vs Nifty 50{" "}
                <span className="dd-muted">both start at 100 on {p.summary.startedOn}</span>
              </h2>
              <EquityVsNiftyChart
                points={p.curve.map((c) => ({ date: c.date, account: c.accountIndex, nifty: c.niftyIndex }))}
              />
              <p className="pt-legend">
                <span className="pt-key pt-key-account" /> account <span className="pt-key pt-key-nifty" />{" "}
                Nifty 50 (closes, no dividends) · {formatInt(p.summary.sessions)} session(s) to{" "}
                {p.summary.asOf}
              </p>
            </section>
            <GoLive perf={p} />
            <ByVersion perf={p} />
          </div>
        </>
      )}

      <section className="dd-card" aria-label="Account details">
        <div className="pt-tabs" role="tablist" aria-label="Account details">
          {TABS.map((t) => (
            <button
              key={t}
              type="button"
              role="tab"
              aria-selected={tab === t}
              className={clsx("pt-tab", tab === t && "pt-tab-active")}
              onClick={() => {
                setTab(t);
              }}
            >
              {t}
            </button>
          ))}
        </div>
        <div role="tabpanel" aria-label={tab}>
          {tab === "Holdings" && <Holdings account={account} />}
          {tab === "Watchlist" && <WatchlistTab accountId={account.id} />}
          {tab === "Closed trades" && <ClosedTrades accountId={account.id} perf={p} />}
          {tab === "Orders" && <Orders accountId={account.id} />}
          {tab === "Activity" && <PaperActivity key={account.id} accountId={account.id} />}
          {tab === "Signal evidence" && <SignalEvidenceTab accountId={account.id} />}
          {tab === "Rules" && (
            <>
              <Rules account={account} />
              <AccountSettingsPanel accountId={account.id} readOnly={account.status === "CLOSED"} />
            </>
          )}
        </div>
      </section>
      <AccountHistory accountId={account.id} />
    </div>
  );
}

function SignalEvidenceTab({ accountId }: { accountId: number }) {
  const snapshots = usePaperSignalSnapshots(accountId);
  return (
    <section className="dd-card" aria-label="Signal-time evidence">
      <h2 className="dd-h2">Immutable signal-time evidence</h2>
      {snapshots.isPending ? (
        <p className="dd-note">Loading signal evidence…</p>
      ) : snapshots.isError ? (
        <p className="dd-error" role="alert">
          Signal evidence could not be loaded: {snapshots.error.message}
        </p>
      ) : (
        <PaperSignalEvidence snapshots={snapshots.data} />
      )}
    </section>
  );
}

function Summary({
  perf,
  account,
  positions,
}: {
  perf: PaperPerformance;
  account: PaperAccount;
  positions: number | undefined;
}) {
  const s = perf.summary;
  const invested = s.equity - account.cash;
  const live = liveTotals(account, usePaperLiveValuation(account.id).data);
  return (
    <section className="pt-kpis" aria-label="Account summary">
      <Kpi
        label="Today"
        value={live ? rupees(live.today) : "—"}
        sub={live ? `${pct(live.todayPct)} · holdings now` : "needs a price for every holding"}
        valueClass={tone(live?.today)}
        subClass={tone(live?.todayPct)}
      />
      <Kpi
        label="Overall now"
        value={live ? rupees(live.overall) : "—"}
        sub={live ? `${pct(live.overallPct)} since start` : "needs a price for every holding"}
        valueClass={tone(live?.overall)}
        subClass={tone(live?.overallPct)}
      />
      <Kpi label="Equity" value={rupees(s.equity)} sub={`at the ${s.asOf} close`} />
      <Kpi
        label="P&L at that close"
        value={rupees(s.pnl)}
        sub={pct(s.returnPct)}
        valueClass={tone(s.pnl)}
        subClass={tone(s.returnPct)}
      />
      <Kpi
        label="vs Nifty 50"
        value={s.excessPct === null ? "—" : `${pct(s.excessPct)} pts`}
        sub={`Nifty ${pct(s.niftyReturnPct)} same period`}
        valueClass={tone(s.excessPct)}
      />
      <Kpi
        label="Cash"
        value={rupees(account.cash)}
        sub={s.equity > 0 ? `${((invested / s.equity) * 100).toFixed(1)}% invested` : "—"}
      />
      <Kpi
        label="Positions"
        value={positions === undefined ? "—" : `${String(positions)} / ${String(account.maxPositions)}`}
        sub="open / slots"
      />
      <Kpi
        label="Drawdown"
        value={pct(s.currentDrawdownPct)}
        sub={`worst ${pct(s.maxDrawdownPct)}`}
        valueClass={s.currentDrawdownPct < 0 ? "dd-down" : undefined}
      />
    </section>
  );
}

function Kpi(props: { label: string; value: string; sub: string; valueClass?: string; subClass?: string }) {
  return (
    <div className="dd-card dd-total">
      <span className="dd-label">{props.label}</span>
      <b className={props.valueClass}>{props.value}</b>
      <span className={clsx("dd-muted", props.subClass)}>{props.sub}</span>
    </div>
  );
}

/** Results per settings version (ADR 0079 slice 5); shown only once an account has more than one. */
function ByVersion({ perf }: { perf: PaperPerformance }) {
  if (perf.versions.length < 2) return null;
  return (
    <section className="dd-card" aria-label="Results by settings version">
      <h2 className="dd-h2">By settings version</h2>
      <table className="dd-table" aria-label="Results by settings version">
        <thead>
          <tr>
            <th>Version</th>
            <th>From</th>
            <th>Until</th>
            <th>Sessions</th>
            <th>Return</th>
            <th>Nifty 50</th>
            <th>Worst drawdown</th>
            <th>Closed trades</th>
            <th>Net P&amp;L</th>
          </tr>
        </thead>
        <tbody>
          {perf.versions.map((v) => (
            <tr key={v.version}>
              <td title={v.reason}>v{v.version}</td>
              <td>{v.from}</td>
              <td>{v.until ?? "now"}</td>
              <td>{v.sessions}</td>
              <td>{v.returnPct.toFixed(2)}%</td>
              <td>{v.niftyReturnPct === null ? "n/a" : `${v.niftyReturnPct.toFixed(2)}%`}</td>
              <td>{v.maxDrawdownPct.toFixed(2)}%</td>
              <td>{v.closedTrades}</td>
              <td>{rupees(v.netPnl)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </section>
  );
}

function GoLive({ perf }: { perf: PaperPerformance }) {
  return (
    <section className="dd-card" aria-label="Go-live criteria">
      <h2 className="dd-h2">
        Go-live criteria{" "}
        <span className={perf.eligible ? "dd-up" : "dd-muted"}>
          {perf.eligible ? "all met: eligible for a go-live decision" : "not eligible yet"}
        </span>
      </h2>
      {perf.goLiveFrom && perf.goLiveFrom !== perf.summary.startedOn && (
        <p className="dd-note">
          Counted from {perf.goLiveFrom}, when the current trading settings took effect; a settings change
          restarts the clock.
        </p>
      )}
      <ol className="pt-criteria">
        {perf.criteria.map((c) => (
          <li key={c.id} aria-label={c.title}>
            <div className="pt-criterion-head">
              <span className="pt-criterion-title">{c.title}</span>
              <span className={clsx("pt-status", `pt-status-${c.status.toLowerCase().replace("_", "-")}`)}>
                {STATUS_LABEL[c.status]}
              </span>
            </div>
            {c.progressPct !== null && (
              <div
                className={clsx("pt-bar", c.id === "drawdown" && "pt-bar-limit")}
                role="progressbar"
                aria-label={`${c.title} progress`}
                aria-valuenow={c.progressPct}
                aria-valuemin={0}
                aria-valuemax={100}
              >
                <span style={{ width: `${String(c.progressPct)}%` }} />
              </div>
            )}
            <p className="dd-note">
              {c.current} · target {c.target}
            </p>
          </li>
        ))}
      </ol>
      <p className="dd-note">
        Meeting every criterion makes the strategy eligible for a separate go-live decision (ADR 0005); it
        never starts live trading. The drawdown bar shows how much of the allowed drawdown has been used.
      </p>
    </section>
  );
}

function Holdings({ account }: { account: PaperAccount }) {
  const brief = useDecisionBrief(account.id);
  const live = usePaperLiveValuation(account.id);
  const liveBySymbol = useMemo(
    () => new Map((live.data?.holdings ?? []).map((h) => [h.symbol, h] as const)),
    [live.data],
  );
  useInstrumentInterest((live.data?.holdings ?? []).map((h) => h.instrumentId));
  if (brief.isPending) return <p className="dd-note">Loading holdings…</p>;
  if (brief.isError) return <p className="dd-error">Holdings could not be loaded: {brief.error.message}</p>;
  const positions = brief.data.positions;
  if (positions.length === 0) return <p className="dd-note">No open positions.</p>;
  return (
    <>
      <table className="dd-table">
        <thead>
          <tr>
            <th scope="col">Share</th>
            <th scope="col">Qty</th>
            <th scope="col">Entry</th>
            <th scope="col">Current price</th>
            <th scope="col">Current value</th>
            <th scope="col">Day P&amp;L</th>
            <th scope="col">Total P&amp;L</th>
            <th scope="col">Exit plan</th>
            <th scope="col">To stop</th>
            <th scope="col">Held</th>
          </tr>
        </thead>
        <tbody>
          {positions.map((p) => {
            const mark = liveBySymbol.get(p.symbol);
            const isLive = (mark?.markBasis ?? mark?.freshness) === "LIVE";
            const price =
              mark?.markPrice === undefined
                ? ((isLive ? mark?.lastPrice : null) ?? p.lastClose)
                : mark.markPrice;
            const value =
              mark?.currentValue === undefined
                ? ((isLive ? mark?.marketValue : null) ?? p.marketValue)
                : mark.currentValue;
            const total =
              mark?.totalPnl === undefined
                ? ((isLive ? mark?.unrealisedPnl : null) ?? p.unrealisedPnl)
                : mark.totalPnl;
            const time = mark?.exchangeTime && new Date(mark.exchangeTime);
            const priceBasis =
              mark?.markBasis === "CORPORATE_ACTION_REVIEW"
                ? "Corporate action review"
                : isLive
                  ? "Live"
                  : price === null
                    ? "Unavailable"
                    : "Last close";
            return (
              <tr key={p.symbol}>
                <th scope="row">
                  <Link to="/v2/stocks/$symbol" params={{ symbol: p.symbol }} className="pt-symbol">
                    {p.symbol}
                  </Link>
                  {p.exitProposed && <span className="dd-pill">exit proposed</span>}
                </th>
                <td>{formatInt(p.quantity)}</td>
                <td>
                  <div>Filled {formatPrice(p.entryPrice)}</div>
                  <div className="dd-muted">
                    {p.entryDate}
                    {mark?.entryFilledAt && ` · ${istHm(new Date(mark.entryFilledAt))} IST`}
                  </div>
                  {mark?.proposedEntryReference != null && (
                    <div className="dd-muted">Proposed ref. {formatPrice(mark.proposedEntryReference)}</div>
                  )}
                  {mark?.approvedEntryLimit != null && (
                    <div className="dd-muted">Limit {formatPrice(mark.approvedEntryLimit)}</div>
                  )}
                </td>
                <td>
                  {price === null ? "—" : formatPrice(price)}
                  <div className={isLive ? "pt-live" : "dd-muted"}>
                    {priceBasis}
                    {isLive && time && ` · ${istHm(time)} IST`}
                    {priceBasis === "Last close" &&
                      ` · ${mark?.markSession ?? p.lastSession ?? "date unavailable"}`}
                  </div>
                  {mark?.markBasis !== "CORPORATE_ACTION_REVIEW" && (
                    <RealtimePriceLabel instrumentId={mark?.instrumentId} />
                  )}
                  {mark?.freshness === "STALE" && mark.markBasis !== "CORPORATE_ACTION_REVIEW" && (
                    <div className="dd-muted">
                      Quote stale{time && ` · ${istDayMonth(time)} ${istHm(time)} IST`}
                    </div>
                  )}
                  {mark?.freshness === "UNAVAILABLE" &&
                    price !== null &&
                    mark.markBasis !== "CORPORATE_ACTION_REVIEW" && (
                      <div className="dd-muted">Live quote unavailable</div>
                    )}
                </td>
                <td>{rupeesAndPaise(value)}</td>
                <td className={tone(mark?.dayPnl ?? null)}>
                  {rupeesAndPaise(mark?.dayPnl)}
                  {mark?.dayReturnPct != null && <div>{mark.dayReturnPct.toFixed(2)}%</div>}
                </td>
                <td className={tone(total)}>
                  {rupeesAndPaise(total)}
                  {mark?.totalReturnPct != null && <div>{mark.totalReturnPct.toFixed(2)}%</div>}
                </td>
                <td>
                  <div>Stop {formatPrice(p.stopPrice)}</div>
                  {mark?.strategyTarget != null && (
                    <div className="dd-muted">Next target {formatPrice(mark.strategyTarget)}</div>
                  )}
                  {mark?.proposedExitReference != null && (
                    <div className="dd-muted">Proposed ref. {formatPrice(mark.proposedExitReference)}</div>
                  )}
                  {mark?.approvedExitLimit != null && (
                    <div className="dd-muted">Limit {formatPrice(mark.approvedExitLimit)}</div>
                  )}
                  {mark?.exitStatus === "APPROVED" && <div className="dd-muted">Awaiting exit fill</div>}
                </td>
                <td
                  className={clsx(
                    p.distanceToStopPct !== null && p.distanceToStopPct < 3 && "dd-warn",
                    p.distanceToStopPct !== null && p.distanceToStopPct <= 0 && "dd-down",
                  )}
                >
                  {p.distanceToStopPct === null ? "—" : `${p.distanceToStopPct.toFixed(1)}%`}
                </td>
                <td>
                  {formatInt(p.sessionsHeld)} / {formatInt(account.maxHoldSessions)}
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>
      <p className="dd-note">
        Day P&amp;L uses the previous session close for overnight positions and the actual entry cost for
        positions opened this session. Total P&amp;L for an open position is after entry costs. Distance to
        stop uses the last stored close.
      </p>
    </>
  );
}

function ClosedTrades({ accountId, perf }: { accountId: number; perf: PaperPerformance | undefined }) {
  const trades = usePaperTrades(accountId);
  const t = perf?.trades;
  return (
    <div className="pt-stack">
      {t && (
        <div className="pt-stats" aria-label="Trade statistics">
          <Stat label="Closed" value={formatInt(t.closed)} />
          <Stat label="Win rate" value={t.winRatePct === null ? "—" : `${t.winRatePct.toFixed(1)}%`} />
          <Stat label="Average win" value={rupees(t.averageWin)} />
          <Stat label="Average loss" value={rupees(t.averageLoss)} />
          <Stat label="Expectancy" value={rupees(t.expectancy)} />
          <Stat label="Profit factor" value={t.profitFactor === null ? "—" : t.profitFactor.toFixed(2)} />
          <Stat label="Net P&L" value={rupees(t.netPnl)} />
          <Stat label="Costs paid" value={rupees(t.costs)} />
        </div>
      )}
      {t && t.byExitReason.length > 0 && (
        <p className="dd-note">
          By exit:{" "}
          {t.byExitReason
            .map((r) => `${label(ORDER_REASON, r.reason)} ${String(r.trades)} (${rupees(r.netPnl)})`)
            .join(" · ")}
        </p>
      )}
      {trades.isPending ? (
        <p className="dd-note">Loading trades…</p>
      ) : trades.isError ? (
        <p className="dd-error">Trades could not be loaded: {trades.error.message}</p>
      ) : trades.data.length === 0 ? (
        <p className="dd-note">
          No closed trades yet. A trade closes when a stop or holding-limit exit fills.
        </p>
      ) : (
        <table className="dd-table">
          <thead>
            <tr>
              <th scope="col">Share</th>
              <th scope="col">Qty</th>
              <th scope="col">Entry</th>
              <th scope="col">Exit</th>
              <th scope="col">Reason</th>
              <th scope="col">Held</th>
              <th scope="col">Costs</th>
              <th scope="col">Exit day P&amp;L</th>
              <th scope="col">Total P&amp;L</th>
            </tr>
          </thead>
          <tbody>
            {trades.data.map((tr) => (
              <tr key={tr.id}>
                <th scope="row">{tr.symbol}</th>
                <td>{formatInt(tr.quantity)}</td>
                <td>
                  <div>{formatPrice(tr.entryPrice)}</div>
                  <div className="dd-muted">
                    {tr.entryDate}
                    {tr.entryFilledAt && ` · ${istHm(new Date(tr.entryFilledAt))} IST`}
                  </div>
                  {tr.proposedEntryReference != null && (
                    <div className="dd-muted">Proposed ref. {formatPrice(tr.proposedEntryReference)}</div>
                  )}
                  {tr.approvedEntryLimit != null && (
                    <div className="dd-muted">Limit {formatPrice(tr.approvedEntryLimit)}</div>
                  )}
                </td>
                <td>
                  <div>{formatPrice(tr.exitPrice)}</div>
                  <div className="dd-muted">
                    {tr.exitDate}
                    {tr.exitFilledAt && ` · ${istHm(new Date(tr.exitFilledAt))} IST`}
                  </div>
                  {tr.proposedExitReference != null && (
                    <div className="dd-muted">Proposed ref. {formatPrice(tr.proposedExitReference)}</div>
                  )}
                  {tr.approvedExitLimit != null && (
                    <div className="dd-muted">Limit {formatPrice(tr.approvedExitLimit)}</div>
                  )}
                  {tr.plannedStop != null && (
                    <div className="dd-muted">Original stop {formatPrice(tr.plannedStop)}</div>
                  )}
                </td>
                <td>{label(ORDER_REASON, tr.exitReason)}</td>
                <td>{formatInt(tr.sessionsHeld)}</td>
                <td>{rupees(tr.costs)}</td>
                <td className={tone(tr.exitDayPnl ?? null)}>
                  {rupeesAndPaise(tr.exitDayPnl)}
                  {tr.exitDayReturnPct != null && <div>{tr.exitDayReturnPct.toFixed(2)}%</div>}
                </td>
                <td className={tone(tr.netPnl)}>
                  {rupeesAndPaise(tr.netPnl)}
                  {tr.totalReturnPct != null && <div>{tr.totalReturnPct.toFixed(2)}%</div>}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </div>
  );
}

function rupeesAndPaise(amount: number | null | undefined) {
  return amount == null ? "—" : `${amount < 0 ? "-" : ""}${formatPrice(Math.abs(amount))}`;
}

function Stat({ label: name, value }: { label: string; value: string }) {
  return (
    <div className="pt-stat">
      <span className="dd-label">{name}</span>
      <b>{value}</b>
    </div>
  );
}

function Orders({ accountId }: { accountId: number }) {
  const orders = usePaperOrders(accountId, 100);
  if (orders.isPending) return <p className="dd-note">Loading orders…</p>;
  if (orders.isError) return <p className="dd-error">Orders could not be loaded: {orders.error.message}</p>;
  if (orders.data.length === 0) return <p className="dd-note">No orders yet.</p>;
  return (
    <table className="dd-table">
      <thead>
        <tr>
          <th scope="col">Share</th>
          <th scope="col">Side</th>
          <th scope="col">Qty</th>
          <th scope="col">Reason</th>
          <th scope="col">Fill date</th>
          <th scope="col">Status</th>
          <th scope="col">Decided</th>
          <th scope="col">Fill</th>
        </tr>
      </thead>
      <tbody>
        {orders.data.map((o) => (
          <tr key={o.id}>
            <th scope="row">{o.symbol}</th>
            <td className={o.side === "BUY" ? "dd-up" : "dd-down"}>{o.side}</td>
            <td>{formatInt(o.approvedQuantity ?? o.quantity)}</td>
            <td>{label(ORDER_REASON, o.reason)}</td>
            <td>{o.fillDate}</td>
            <td>
              <span className={clsx("pt-order-status", `pt-tone-${STATUS_TONE[o.status] || "n"}`)}>
                {o.status === "APPROVED"
                  ? o.sessionLimit
                    ? "Awaiting limit price"
                    : "Awaiting opening price"
                  : o.status.toLowerCase()}
              </span>
              {o.status === "UNFILLED" && o.statusNote && <div className="dd-muted">{o.statusNote}</div>}
            </td>
            <td>
              {o.decidedAt
                ? `${o.decidedBy ?? ""} ${istDayMonth(new Date(o.decidedAt))} ${istHm(new Date(o.decidedAt))}`
                : "—"}
            </td>
            <td>
              {o.fillPrice === null ? "—" : formatPrice(o.fillPrice)}
              {o.filledAt && (
                <div className="dd-muted">
                  {istDayMonth(new Date(o.filledAt))} {istHm(new Date(o.filledAt))} IST
                  {o.fillBasis === "LIVE_LIMIT_TRADE" ? " · Live limit" : " · Session open"}
                </div>
              )}
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

const ADDED_FROM: Record<WatchlistRow["addedFrom"], string> = {
  RADAR: "radar",
  STOCK_PAGE: "stock page",
  OTHER: "other",
};

/** The moving price when it streams, else what the server last knew (refreshed every 30 seconds). */
function WatchPrice({ item: i }: { item: WatchlistRow }) {
  const streamed = useRealtimePrice(i.instrumentId);
  if (streamed?.price && streamed.status !== "DAILY_CLOSE")
    return <LivePrice instrumentId={i.instrumentId} />;
  if (i.live.price !== null && i.live.freshness !== "UNAVAILABLE")
    return (
      <span className={i.live.freshness === "LIVE" ? tone(i.liveChangePct) : "dd-muted"}>
        {formatPrice(i.live.price)} {i.live.freshness === "LIVE" ? `(${pct(i.liveChangePct)})` : "· stale"}
      </span>
    );
  return (
    <span className="dd-muted">
      {i.lastClose === null ? "—" : `${formatPrice(i.lastClose)} · last close`}
    </span>
  );
}

/** This account's watchlist (ADR 0075): moves since added, the radar now, live price when streaming. */
function WatchlistTab({ accountId }: { accountId: number }) {
  const list = useWatchlist(accountId);
  const remove = useRemoveFromWatchlist();
  useInstrumentInterest((list.data?.items ?? []).map((item) => item.instrumentId));
  if (list.isPending) return <p className="dd-note">Loading watchlist…</p>;
  if (list.isError)
    return <p className="dd-error">The watchlist could not be loaded: {list.error.message}</p>;
  const w = list.data;
  if (w.items.length === 0)
    return (
      <p className="dd-note">
        Nothing on {w.accountName}'s watchlist yet. Add shares from the{" "}
        <Link to="/v2/opportunities">Opportunity Radar</Link> or any stock page.
      </p>
    );
  return (
    <>
      <p className="dd-note">
        {w.count} of {w.maxItems} · closes from {w.session ?? "—"} ({w.source}); live prices only while the
        feed is streaming (NIFTY 500). A watchlist never places orders.
      </p>
      {remove.error && (
        <p className="dd-error" role="alert">
          {remove.error.message}
        </p>
      )}
      <table className="dd-table" aria-label="Watchlist">
        <thead>
          <tr>
            <th scope="col">Share</th>
            <th scope="col">Added</th>
            <th scope="col">Live price · today</th>
            <th scope="col">Last close</th>
            <th scope="col">Session before</th>
            <th scope="col">Since added</th>
            <th scope="col">Radar now</th>
            <th scope="col">Note</th>
            <th scope="col">
              <span className="sr-only">Buy</span>
            </th>
            <th scope="col">
              <span className="sr-only">Remove</span>
            </th>
          </tr>
        </thead>
        <tbody>
          {w.items.map((i) => (
            <tr key={i.instrumentId}>
              <th scope="row">
                <Link className="pt-symbol" to="/v2/stocks/$symbol" params={{ symbol: i.symbol }}>
                  {i.symbol}
                </Link>
              </th>
              <td>
                {istDayMonth(new Date(i.addedAt))}{" "}
                <span className="wl-by">
                  {i.addedBy === "AUTO" ? "auto" : "you"} · {ADDED_FROM[i.addedFrom]}
                </span>
              </td>
              <td>
                <WatchPrice item={i} />
              </td>
              <td>{i.lastClose === null ? "—" : formatPrice(i.lastClose)}</td>
              <td className={tone(i.dayChangePct)}>{pct(i.dayChangePct)}</td>
              <td className={tone(i.sinceAddedPct)}>{pct(i.sinceAddedPct)}</td>
              <td>
                {i.radar.score === null
                  ? "not scored"
                  : `${i.radar.score.toFixed(0)}${i.radar.onRadar ? ` · #${String(i.radar.rank)}` : " · off radar"}`}
              </td>
              <td>{i.note ?? ""}</td>
              <td>
                <PaperBuyButton symbol={i.symbol} accountId={accountId} />
              </td>
              <td>
                <button
                  type="button"
                  className="wl-remove"
                  disabled={remove.isPending}
                  aria-label={`Remove ${i.symbol} from the watchlist`}
                  onClick={() => {
                    remove.mutate({ accountId, instrumentId: i.instrumentId });
                  }}
                >
                  Remove
                </button>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </>
  );
}

function Rules({ account: a }: { account: PaperAccount }) {
  const rows: [string, ReactNode][] = [
    ["Screen", screenTitle(a.screen)],
    ["Capital", rupees(a.initialCapital)],
    ["Positions", `up to ${String(a.maxPositions)}`],
    ["Risk per trade", `${(a.riskPerTrade * 100).toFixed(2)}% of equity`],
    ["Max position", `${(a.maxPosition * 100).toFixed(0)}% of equity`],
    ["Stop", `${String(a.atrMultiple)} × ATR(14)`],
    ["Holding limit", `${String(a.maxHoldSessions)} sessions`],
    [
      "Regime filter",
      a.regimeFilter ? "on: buys only while Nifty 50 is above its 200-session average" : "off",
    ],
    ["Slippage", `${String(a.slippageBps)} bps`],
    ["Started", a.startedOn],
  ];
  return (
    <div className="pt-rules">
      <dl aria-label="Account rules">
        {rows.map(([k, v]) => (
          <div key={k}>
            <dt>{k}</dt>
            <dd>{v}</dd>
          </div>
        ))}
      </dl>
      <section aria-label="Written go-live criteria">
        <span className="dd-label">Go-live criteria as written</span>
        <p className="dd-note pt-criteria-text">{a.goLiveCriteria ?? "None recorded."}</p>
      </section>
    </div>
  );
}

/** What was recorded about this account (ADR 0079): decisions, switches, holder changes. */
function AccountHistory({ accountId }: { accountId: number }) {
  const history = useAccountHistory(accountId);
  return (
    <section className="dd-card" aria-label="Account history">
      <h2 className="dd-h2">History</h2>
      {history.isError && <p className="dd-error">The history could not be loaded.</p>}
      {history.data && <AuditTable entries={history.data} label="Account history entries" />}
    </section>
  );
}
