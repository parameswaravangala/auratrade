import { getRouteApi, Link } from "@tanstack/react-router";
import clsx from "clsx";
import { useState, type ReactNode } from "react";
import {
  useFeedMonitorStatus,
  useIntradayOpportunities,
  usePaperAccount,
  usePaperAccounts,
  usePaperLiveValuation,
  usePaperOrders,
  usePaperSignalSnapshots,
  usePaperTrades,
} from "@/api/queries";
import type {
  FeedMonitorStatus,
  IntradayOpportunity,
  PaperAccount,
  PaperAccountView,
  PaperLiveValuation,
  PaperOrder,
  PaperSignalSnapshot,
  PaperTrade,
} from "@/api/schemas";
import { Panel } from "@/components/Panel";
import { Empty, ErrorState, Loading } from "@/components/States";
import { EquityChart } from "@/features/playbooks/EquityChart";
import { formatDuration, formatInt, formatPrice, formatSigned } from "@/lib/format";
import { ORDER_REASON, riskToStop, summarise } from "@/lib/paper";
import { label, screenTitle } from "@/lib/playbook";
import { pickAccount } from "./account";
import { AccountPicker } from "./AccountPicker";

const route = getRouteApi("/portfolio");
const tone = (n: number) => (n > 0 ? "text-up" : n < 0 ? "text-dn" : "");

/** A paper account: equity, open positions, the closed-trade journal and the rules it trades by. */
export function PaperPortfolio() {
  const search = route.useSearch();
  const navigate = route.useNavigate();
  const accounts = usePaperAccounts();
  const account = pickAccount(accounts.data, search.account);
  const view = usePaperAccount(account?.id);
  const trades = usePaperTrades(account?.id);
  const snapshots = usePaperSignalSnapshots(account?.id);
  const orders = usePaperOrders(account?.id);
  const opportunities = useIntradayOpportunities();
  const feed = useFeedMonitorStatus();
  const liveValuation = usePaperLiveValuation(account?.id);
  const [tab, setTab] = useState<"overview" | "activity" | "evidence" | "rules">("overview");

  if (accounts.isPending) return <Loading label="Loading paper accounts" />;
  if (accounts.isError) {
    return <ErrorState error={accounts.error} onRetry={() => void accounts.refetch()} />;
  }
  if (!account) {
    return (
      <div className="mx-auto max-w-3xl pt-6">
        <Panel title="Paper portfolio">
          <Empty title="No paper account yet">
            <p className="m-0 text-xs">Open one with POST /api/v1/paper/accounts (dev profile).</p>
          </Empty>
        </Panel>
      </div>
    );
  }

  return (
    <div className="grid gap-4" data-testid="paper-portfolio-workbench">
      <div
        className={clsx(
          "flex flex-wrap items-center justify-between gap-3",
          "rounded-xl border border-line bg-s1 px-4 py-3",
        )}
      >
        <div className="min-w-0">
          <div className="flex flex-wrap items-center gap-2">
            <h2 className="m-0 text-sm font-semibold text-tx">Paper trading workbench</h2>
            <span className="tag tag-w">SIMULATION ONLY</span>
            <span className={clsx("tag", account.active ? "tag-g" : "tag-r")}>
              {account.active ? "ACCOUNT ACTIVE" : "ACCOUNT INACTIVE"}
            </span>
          </div>
          <p className="m-0 mt-1 text-[11px] text-tx3">
            Portfolio, market-data health and research candidates · no live orders
          </p>
        </div>
        <AccountPicker
          accounts={accounts.data}
          current={account}
          onSelect={(id) => void navigate({ search: { account: id } })}
        />
      </div>

      {view.isPending ? (
        <Panel title="Portfolio overview">
          <Loading label="Loading the account" />
        </Panel>
      ) : view.isError ? (
        <Panel title="Portfolio overview">
          <ErrorState error={view.error} onRetry={() => void view.refetch()} />
        </Panel>
      ) : (
        <Panel
          title="Portfolio overview"
          badge={<span className="tag tag-w">paper · no broker</span>}
        >
          <Overview view={view.data} valuation={liveValuation.data} />
        </Panel>
      )}

      <div className="grid min-w-0 gap-4 xl:grid-cols-[minmax(0,1.35fr)_minmax(340px,0.85fr)]">
        <Panel
          title="Open positions"
          aside={
            view.data
              ? `${String(view.data.positions.length)} / ${String(account.maxPositions)} slots`
              : undefined
          }
        >
          {view.isPending ? (
            <Loading label="Loading positions" />
          ) : view.isError ? (
            <ErrorState error={view.error} onRetry={() => void view.refetch()} />
          ) : (
            <Positions view={view.data} valuation={liveValuation.data} />
          )}
        </Panel>
        <Panel title="Market data health" aside="live feed diagnostics">
          {feed.isPending ? (
            <Loading label="Checking feed health" />
          ) : feed.isError ? (
            <ErrorState error={feed.error} onRetry={() => void feed.refetch()} />
          ) : (
            <MarketDataHealth status={feed.data} />
          )}
        </Panel>
      </div>

      <div className="grid min-w-0 gap-4 xl:grid-cols-[minmax(0,1.35fr)_minmax(340px,0.85fr)]">
        <Panel
          title="Intraday opportunity radar"
          badge={<span className="tag tag-b">Research only</span>}
          aside="refreshes every 5 seconds"
        >
          {opportunities.isPending ? (
            <Loading label="Loading intraday candidates" />
          ) : opportunities.isError ? (
            <ErrorState error={opportunities.error} onRetry={() => void opportunities.refetch()} />
          ) : (
            <OpportunityPreview items={opportunities.data ?? []} />
          )}
        </Panel>
        <Panel
          title="Awaiting your decision"
          aside={
            <Link
              to="/approvals"
              search={{ account: account.id }}
              className="text-xs text-a hover:underline"
            >
              Open approval queue →
            </Link>
          }
        >
          {view.isPending ? (
            <Loading label="Loading proposed orders" />
          ) : view.isError ? (
            <ErrorState error={view.error} />
          ) : (
            <PendingOrders orders={view.data.proposed} />
          )}
        </Panel>
      </div>

      <div
        className="flex flex-wrap gap-1 border-b border-line"
        role="tablist"
        aria-label="Portfolio sections"
      >
        {([
          ["overview", "Performance"],
          ["activity", "Journal & activity"],
          ["evidence", "Signal evidence"],
          ["rules", "Account rules"],
        ] as const).map(([key, labelText]) => (
          <button
            key={key}
            type="button"
            role="tab"
            aria-selected={tab === key}
            onClick={() => setTab(key)}
            className={clsx(
              "border-b-2 px-3 py-2 text-xs transition",
              tab === key
                ? "border-a text-a"
                : "border-transparent text-tx3 hover:text-tx",
            )}
          >
            {labelText}
          </button>
        ))}
      </div>

      {tab === "overview" && (
        <Panel
          title="Equity curve & performance"
          aside={view.data ? `${String(view.data.equity.length)} sessions` : undefined}
        >
          {view.isPending ? (
            <Loading />
          ) : view.isError ? (
            <ErrorState error={view.error} />
          ) : (
            <Performance view={view.data} />
          )}
        </Panel>
      )}
      {tab === "activity" && (
        <div className="grid gap-4 xl:grid-cols-2">
          <Panel
            title="Closed-trade journal"
            aside={trades.data ? `${String(trades.data.length)} closed trades` : undefined}
          >
            {trades.isPending ? (
              <Loading label="Loading the journal" />
            ) : trades.isError ? (
              <ErrorState error={trades.error} onRetry={() => void trades.refetch()} />
            ) : (
              <Journal trades={trades.data} />
            )}
          </Panel>
          <Panel
            title="Order activity"
            aside={orders.data ? `${String(orders.data.length)} recent orders` : undefined}
          >
            {orders.isPending ? (
              <Loading label="Loading order activity" />
            ) : orders.isError ? (
              <ErrorState error={orders.error} onRetry={() => void orders.refetch()} />
            ) : (
              <OrderActivity orders={orders.data} />
            )}
          </Panel>
        </div>
      )}
      {tab === "evidence" && (
        <Panel
          title="Immutable signal-time evidence"
          aside={snapshots.data ? `${String(snapshots.data.length)} captured` : undefined}
        >
          {snapshots.isPending ? (
            <Loading label="Loading signal evidence" />
          ) : snapshots.isError ? (
            <ErrorState error={snapshots.error} onRetry={() => void snapshots.refetch()} />
          ) : (
            <SignalEvidence snapshots={snapshots.data} />
          )}
        </Panel>
      )}
      {tab === "rules" && (
        <Panel title="Account rules & go-live criteria">
          <Rules account={account} />
        </Panel>
      )}
    </div>
  );
}

function Performance({ view }: { view: PaperAccountView }) {
  const days = view.equity.map((point) => ({ ...point, benchmark: null }));
  if (days.length < 2) {
    return (
      <p className="m-0 px-4 py-4 text-xs text-tx3">
        The equity curve appears after at least two paper sessions have been recorded. Values are
        marked at the session close.
      </p>
    );
  }
  return (
    <figure className="m-0 px-4 pt-3 pb-4">
      <figcaption className="mb-2 text-[11px] text-tx3">
        <span className="text-a">━</span> paper equity at each close · log scale
      </figcaption>
      <div className="h-[260px]">
        <EquityChart days={days} />
      </div>
    </figure>
  );
}

function MarketDataHealth({ status }: { status: FeedMonitorStatus }) {
  const f = status.feed;
  const p = status.persistence;
  const n = status.nifty500;
  const feedTone =
    f.state === "STREAMING"
      ? "tag-g"
      : ["CONNECTED_STALE", "ERROR", "MISCONFIGURED", "DISCONNECTED"].includes(f.state)
        ? "tag-r"
        : "tag-w";
  const lastTick = f.lastTickAt
    ? new Intl.DateTimeFormat("en-IN", {
        timeZone: "Asia/Kolkata",
        hour: "2-digit",
        minute: "2-digit",
        second: "2-digit",
      }).format(new Date(f.lastTickAt)) + " IST"
    : "No tick received";
  return (
    <div className="grid gap-3 px-4 py-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div>
          <div className="text-[10px] uppercase tracking-wider text-tx3">WebSocket state</div>
          <div className="mt-1 text-sm font-semibold text-tx">
            {f.state.replaceAll("_", " ")}
          </div>
        </div>
        <span className={clsx("tag", feedTone)}>
          {f.connected ? "SOCKET CONNECTED" : "SOCKET NOT CONNECTED"}
        </span>
      </div>
      <div className="grid grid-cols-2 gap-2 sm:grid-cols-3">
        <MiniMetric label="Active subscriptions" value={formatInt(f.activeSubscriptions)} />
        <MiniMetric label="Ticks / last minute" value={formatInt(f.ticksLastMinute)} />
        <MiniMetric label="Last tick" value={lastTick} />
        <MiniMetric
          label="NIFTY 500 mapping"
          value={`${formatInt(n.mappedSubscriptions)} / ${formatInt(n.constituents)}`}
        />
        <MiniMetric
          label="Persistence queue"
          value={`${formatInt(p.queueDepth)} / ${formatInt(p.queueCapacity)}`}
        />
        <MiniMetric label="Persistence failures" value={formatInt(p.failureCount)} />
      </div>
      {(f.lastError || p.lastError || n.detail) && (
        <p className="m-0 rounded-lg border border-line bg-s2 p-2 text-[11px] text-tx2">
          {f.lastError ?? p.lastError ?? n.detail}
        </p>
      )}
      <p className="m-0 text-[10px] text-tx3">
        Observed{" "}
        {new Intl.DateTimeFormat("en-IN", {
          timeZone: "Asia/Kolkata",
          hour: "2-digit",
          minute: "2-digit",
          second: "2-digit",
        }).format(new Date(status.observedAt))}{" "}
        IST · feed connection alone does not mean fresh ticks are arriving.
      </p>
    </div>
  );
}

function MiniMetric({ label: metricLabel, value }: { label: string; value: string }) {
  return (
    <div className="min-w-0 rounded-lg border border-line bg-s2/50 px-2.5 py-2">
      <div className="text-[9px] uppercase tracking-wider text-tx3">{metricLabel}</div>
      <div className="num mt-1 truncate text-xs font-semibold text-tx">{value}</div>
    </div>
  );
}

function OpportunityPreview({ items }: { items: IntradayOpportunity[] }) {
  const visible = [...items]
    .filter((item) => !["INVALIDATED", "EXPIRED"].includes(item.state))
    .sort((a, b) => b.score - a.score)
    .slice(0, 6);
  if (visible.length === 0) {
    return (
      <Empty title="No active intraday candidates">
        <p className="m-0 text-xs">
          Candidates appear when the intraday signal engine detects and records a setup. No
          candidate is treated as a paper position.
        </p>
      </Empty>
    );
  }
  return (
    <div className="overflow-x-auto px-4 pt-2 pb-3">
      <table className="w-full min-w-[520px] text-left text-xs">
        <thead className="text-[10px] uppercase tracking-wider text-tx3">
          <tr className="border-b border-line">
            <th className="py-2 font-medium">Instrument</th>
            <th className="py-2 font-medium">Signal</th>
            <th className="py-2 text-right font-medium">Score</th>
            <th className="py-2 text-right font-medium">Rel. vol.</th>
            <th className="py-2 text-right font-medium">State</th>
          </tr>
        </thead>
        <tbody>
          {visible.map((item) => (
            <tr key={item.id} className="border-b border-line/70">
              <td className="py-2">
                <Link
                  to="/dossier"
                  search={{ symbol: item.symbol }}
                  className="font-semibold text-tx hover:text-a"
                >
                  {item.symbol}
                </Link>
                <div className="max-w-[150px] truncate text-[10px] text-tx3">{item.name}</div>
              </td>
              <td className="py-2 text-tx2">{item.signalType.replaceAll("_", " ")}</td>
              <td className="num py-2 text-right text-tx">{item.score}</td>
              <td className="num py-2 text-right text-tx">{item.relativeVolume.toFixed(2)}×</td>
              <td className="py-2 text-right">
                <span className="tag">{item.state.replaceAll("_", " ")}</span>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      <p className="m-0 mt-2 text-[10px] text-tx3">
        Research candidates only. Scores are engine scores, not probabilities or approval to trade.
      </p>
    </div>
  );
}

function PendingOrders({ orders }: { orders: PaperOrder[] }) {
  if (orders.length === 0) {
    return (
      <Empty title="No orders awaiting a decision">
        <p className="m-0 text-xs">
          New paper proposals appear here after the paper strategy run. You remain in control of
          every approval.
        </p>
      </Empty>
    );
  }
  return (
    <div className="grid gap-2 px-4 py-3">
      {orders.slice(0, 5).map((order) => (
        <div
          key={order.id}
          className={clsx(
            "flex flex-wrap items-center justify-between gap-2",
            "rounded-lg border border-line bg-s2/40 px-3 py-2",
          )}
        >
          <div>
            <div className="flex items-center gap-2">
              <span className={clsx("tag", order.side === "BUY" ? "tag-g" : "tag-r")}>
                {order.side}
              </span>
              <Link
                to="/dossier"
                search={{ symbol: order.symbol }}
                className="text-xs font-semibold text-tx hover:text-a"
              >
                {order.symbol}
              </Link>
            </div>
            <div className="mt-1 text-[10px] text-tx3">
              {formatInt(order.quantity)} shares · fill date {order.fillDate}
            </div>
          </div>
          <span className="tag tag-w">Awaiting review</span>
        </div>
      ))}
      <Link
        to="/approvals"
        search={{ account: orders[0].accountId }}
        className="text-xs text-a hover:underline"
      >
        Review all proposed orders →
      </Link>
    </div>
  );
}

function OrderActivity({ orders }: { orders: PaperOrder[] }) {
  if (orders.length === 0) return <Empty title="No order activity yet" />;
  return (
    <div className="overflow-x-auto px-4 pt-2 pb-4">
      <table className="w-full text-left text-xs">
        <thead className="text-[10px] uppercase tracking-wider text-tx3">
          <tr>
            <th className="py-2 font-medium">Order</th>
            <th className="py-2 font-medium">Side</th>
            <th className="py-2 font-medium">Status</th>
            <th className="py-2 text-right font-medium">Qty</th>
            <th className="py-2 font-medium">Fill date</th>
          </tr>
        </thead>
        <tbody>
          {orders.map((order) => (
            <tr key={order.id} className="border-t border-line">
              <td className="py-2">
                <Link
                  to="/dossier"
                  search={{ symbol: order.symbol }}
                  className="font-semibold text-tx hover:text-a"
                >
                  {order.symbol}
                </Link>
                <div className="text-[10px] text-tx3">#{order.id}</div>
              </td>
              <td className="py-2 text-tx2">{order.side}</td>
              <td className="py-2">
                <span className="tag">{order.status}</span>
              </td>
              <td className="num py-2 text-right text-tx2">
                {formatInt(order.approvedQuantity ?? order.quantity)}
              </td>
              <td className="num py-2 text-tx2">{order.fillDate}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

function Overview({
  view,
  valuation,
}: {
  view: PaperAccountView;
  valuation?: PaperLiveValuation;
}) {
  const a = view.account;
  const s = summarise(view);
  const last = view.equity.at(-1);
  const openRisk = view.positions.reduce((total, p) => total + Math.max(0, riskToStop(p)), 0);
  const invested = valuation?.investedValue ?? s.invested;
  const cashPct = s.equity > 0 ? (a.cash / s.equity) * 100 : 0;
  const investedPct = s.equity > 0 ? (invested / s.equity) * 100 : 0;
  const riskPct = a.initialCapital > 0 ? (openRisk / a.initialCapital) * 100 : 0;
  const riskBarPercent = Math.max(
    0,
    Math.min(100, (riskPct / Math.max(a.riskPerTrade * 100, 1)) * 100),
  );
  const riskBarWidth = `${riskBarPercent}%`;
  const allocationLabel = [
    `Cash ${cashPct.toFixed(1)} percent`,
    `deployed ${investedPct.toFixed(1)} percent`,
  ].join("; ");
  const valuationStatus = valuation?.status.replaceAll("_", " ");
  const valuationLabel = valuation
    ? `${valuation.freshQuotes}/${valuation.positions} fresh quotes · ${valuationStatus}`
    : "Waiting for live quote valuation";
  const days = view.equity.map((point) => ({ ...point, benchmark: null }));

  return (
    <div className="grid gap-4 px-4 pt-4 pb-4">
      <div className="grid gap-3 sm:grid-cols-2 xl:grid-cols-4" aria-label="Portfolio summary">
        <div className="rounded-xl border border-line bg-s2/60 p-3">
          <div className="flex items-center justify-between gap-2">
            <span className="text-[10px] uppercase tracking-[.12em] text-tx3">
              Recorded equity (EOD)
            </span>
            <span className="tag tag-b">PAPER</span>
          </div>
          <div className="num mt-2 text-2xl font-semibold tracking-tight text-tx">
            {formatPrice(s.equity)}
          </div>
          <div className="mt-1 text-[10px] text-tx3">
            {last ? `Marked at ${last.date} close` : "Awaiting first account valuation"}
          </div>
        </div>
        <div className="rounded-xl border border-line bg-s2/60 p-3">
          <div className="text-[10px] uppercase tracking-[.12em] text-tx3">Total return</div>
          <div
            className={clsx(
              "num mt-2 text-2xl font-semibold tracking-tight",
              tone(s.returnPct),
            )}
          >
            {formatSigned(s.returnPct, 2)}
          </div>
          <div className="mt-1 text-[10px] text-tx3">
            Since inception · capital {formatPrice(a.initialCapital)}
          </div>
        </div>
        <div className="rounded-xl border border-line bg-s2/60 p-3">
          <div className="text-[10px] uppercase tracking-[.12em] text-tx3">Available cash</div>
          <div className="num mt-2 text-2xl font-semibold tracking-tight text-tx">
            {formatPrice(a.cash)}
          </div>
          <div className="mt-1 text-[10px] text-tx3">{cashPct.toFixed(1)}% of marked equity</div>
        </div>
        <div className="rounded-xl border border-line bg-s2/60 p-3">
          <div className="text-[10px] uppercase tracking-[.12em] text-tx3">Deployed at entry</div>
          <div className="num mt-2 text-2xl font-semibold tracking-tight text-tx">
            {formatPrice(invested)}
          </div>
          <div className="mt-1 text-[10px] text-tx3">
            {view.positions.length} open positions · {investedPct.toFixed(1)}% of marked equity
          </div>
        </div>
      </div>

      <div className="grid gap-3 xl:grid-cols-[minmax(0,1.35fr)_minmax(280px,.65fr)]">
        <section
          className="rounded-xl border border-line bg-s2/30 p-3"
          aria-label="Capital allocation"
        >
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div>
              <h3 className="m-0 text-xs font-semibold text-tx">Capital allocation</h3>
              <p className="m-0 mt-1 text-[10px] text-tx3">
                Entry-cost basis versus available cash
              </p>
            </div>
            <span className="text-[10px] text-tx3">
              Account limit {formatPrice(a.initialCapital)}
            </span>
          </div>
          <div
            className="mt-4 flex h-3 overflow-hidden rounded-full bg-s3"
            role="img"
            aria-label={allocationLabel}
          >
            <div
              className="bg-a transition-all"
              style={{ width: `${Math.max(0, Math.min(100, investedPct))}%` }}
            />
            <div
              className="bg-up/70 transition-all"
              style={{ width: `${Math.max(0, Math.min(100 - investedPct, cashPct))}%` }}
            />
          </div>
          <div className="mt-3 flex flex-wrap gap-x-5 gap-y-2 text-[11px]">
            <span className="inline-flex items-center gap-2 text-tx2">
              <i className="h-2 w-2 rounded-sm bg-a" /> Deployed{" "}
              <b className="num font-medium text-tx">{formatPrice(invested)}</b>
            </span>
            <span className="inline-flex items-center gap-2 text-tx2">
              <i className="h-2 w-2 rounded-sm bg-up/70" /> Cash{" "}
              <b className="num font-medium text-tx">{formatPrice(a.cash)}</b>
            </span>
          </div>
        </section>
        <section className="rounded-xl border border-line bg-s2/30 p-3" aria-label="Portfolio risk">
          <div className="flex items-center justify-between gap-2">
            <h3 className="m-0 text-xs font-semibold text-tx">Open risk to stops</h3>
            <span className="tag tag-w">{riskPct.toFixed(2)}% of capital</span>
          </div>
          <div className="num mt-3 text-xl font-semibold text-tx">{formatPrice(openRisk)}</div>
          <div className="mt-2 h-2 overflow-hidden rounded-full bg-s3">
            <div
              className="h-full rounded-full bg-dn/80"
              style={{
                width: riskBarWidth,
              }}
            />
          </div>
          <div className="mt-2 flex justify-between gap-2 text-[10px] text-tx3">
            <span>{view.positions.length} active positions</span>
            <span>Limit {a.maxPositions}</span>
          </div>
        </section>
      </div>

      <div className="grid gap-3 sm:grid-cols-2">
        <div className="rounded-xl border border-line bg-s2/30 px-3 py-3">
          <div className="text-[10px] uppercase tracking-wider text-tx3">Live market value</div>
          <div className="num mt-1 text-lg font-semibold text-tx">
            {valuation?.marketValue == null ? "—" : formatPrice(valuation.marketValue)}
          </div>
          <div className="mt-1 text-[10px] text-tx3">
            {valuationLabel}
          </div>
        </div>
        <div className="rounded-xl border border-line bg-s2/30 px-3 py-3">
          <div className="text-[10px] uppercase tracking-wider text-tx3">Unrealised P&amp;L</div>
          <div
            className={clsx(
              "num mt-1 text-lg font-semibold",
              valuation?.unrealisedPnl == null ? "text-tx3" : tone(valuation.unrealisedPnl),
            )}
          >
            {valuation?.unrealisedPnl == null ? "—" : formatPrice(valuation.unrealisedPnl)}
          </div>
          <div className="mt-1 text-[10px] text-tx3">
            Marked only when every holding has a fresh tick
          </div>
        </div>
      </div>

      <div className="grid grid-cols-2 gap-2 sm:grid-cols-4">
        <MiniMetric label="Open positions" value={`${view.positions.length} / ${a.maxPositions}`} />
        <MiniMetric
          label="Risk / trade"
          value={`${(a.riskPerTrade * 100).toFixed(2)}% of equity`}
        />
        <MiniMetric label="Pending decisions" value={formatInt(view.proposed.length)} />
        <MiniMetric label="Sessions recorded" value={formatInt(view.equity.length)} />
      </div>

      <div
        className={clsx(
          "rounded-lg border border-line/80 bg-s2/30",
          "px-3 py-2 text-[10px] leading-relaxed text-tx3",
        )}
      >
        Live market value and unrealised P&amp;L are based on the latest Upstox tick. They are shown
        only when every open holding has a fresh quote; this is separate from the end-of-session
        equity ledger.
      </div>
      {view.proposed.length > 0 && (
        <Link
          to="/approvals"
          search={{ account: a.id }}
          className="text-xs text-a hover:underline"
        >
          {view.proposed.length} proposed{" "}
          {view.proposed.length === 1 ? "order waits" : "orders wait"} for your decision →
        </Link>
      )}
      {days.length >= 2 && (
        <div className="rounded-xl border border-line bg-s2/20 px-3 pt-3 pb-2">
          <div className="mb-2 flex items-center justify-between">
            <h3 className="m-0 text-xs font-semibold text-tx">Portfolio equity curve</h3>
            <span className="text-[10px] text-tx3">{days.length} sessions</span>
          </div>
          <div className="h-[210px]">
            <EquityChart days={days} />
          </div>
        </div>
      )}
    </div>
  );
}

function Positions({
  view,
  valuation,
}: {
  view: PaperAccountView;
  valuation?: PaperLiveValuation;
}) {
  if (view.positions.length === 0) return <Empty title="No open positions" />;
  const maxHold = view.account.maxHoldSessions;
  const liveById = new Map(
    (valuation?.holdings ?? []).map((holding) => [holding.instrumentId, holding]),
  );
  const totalInvested = valuation?.investedValue ?? null;
  const totalRisk = view.positions.reduce(
    (total, position) => total + Math.max(0, riskToStop(position)),
    0,
  );

  return (
    <div className="min-w-0">
      <div
        className="flex flex-wrap items-center justify-between gap-3 border-b border-line px-4 py-3"
      >
        <div>
          <div className="text-xs font-semibold text-tx">Current holdings</div>
          <div className="mt-1 text-[10px] text-tx3">
            Live quotes refresh every 2 seconds · entry-cost basis ·{" "}
            {view.positions.length} active{" "}
            {view.positions.length === 1 ? "position" : "positions"}
          </div>
        </div>
        <div className="flex gap-4 text-right">
          <div>
            <div className="text-[9px] uppercase tracking-wider text-tx3">Invested</div>
            <div className="num text-xs font-semibold text-tx">
              {totalInvested == null ? "—" : formatPrice(totalInvested)}
            </div>
          </div>
          <div>
            <div className="text-[9px] uppercase tracking-wider text-tx3">Risk to stops</div>
            <div className="num text-xs font-semibold text-dn">{formatPrice(totalRisk)}</div>
          </div>
        </div>
      </div>
      <div className="overflow-x-auto px-4 pt-2 pb-3">
        <table
          className="w-full min-w-[1050px] border-collapse text-xs"
          aria-label="Open positions"
        >
          <thead>
            <tr
              className={clsx(
                "border-b border-line text-left",
                "text-[10px] uppercase tracking-wider text-tx3",
              )}
            >
              <Th>Instrument</Th>
              <Th right>Qty</Th>
              <Th right>Avg. entry</Th>
              <Th right>LTP</Th>
              <Th right>Position P&amp;L</Th>
              <Th right>Return</Th>
              <Th right>Market value</Th>
              <Th right>Volume</Th>
              <Th right>Stop loss</Th>
              <Th right>Risk</Th>
              <Th right>Holding</Th>
              <Th>Quote</Th>
            </tr>
          </thead>
          <tbody>
            {view.positions.map((position) => {
              const live = liveById.get(position.instrumentId);
              const risk = Math.max(0, riskToStop(position));
              const fresh = live?.freshness === "LIVE";
              return (
                <tr
                  key={position.instrumentId}
                  className="border-b border-line/70 transition-colors hover:bg-s2/50"
                >
                  <td className="py-2.5">
                    <Link
                      to="/dossier"
                      search={{ symbol: position.symbol }}
                      className="font-semibold text-tx hover:text-a"
                    >
                      {position.symbol}
                    </Link>
                    <div className="mt-0.5 text-[9px] text-tx3">NSE · CASH</div>
                  </td>
                  <Td>{formatInt(position.quantity)}</Td>
                  <Td>{formatPrice(position.entryPrice)}</Td>
                  <Td cls={fresh ? "text-tx" : "text-tx3"}>
                    {live?.lastPrice == null ? "—" : formatPrice(live.lastPrice)}
                  </Td>
                  <Td
                    cls={
                      fresh && live?.unrealisedPnl != null
                        ? tone(live.unrealisedPnl)
                        : "text-tx3"
                    }
                  >
                    {live?.unrealisedPnl == null ? "—" : formatPrice(live.unrealisedPnl)}
                  </Td>
                  <Td
                    cls={fresh && live?.returnPct != null ? tone(live.returnPct) : "text-tx3"}
                  >
                    {live?.returnPct == null ? "—" : formatSigned(live.returnPct, 2)}
                  </Td>
                  <Td>{live?.marketValue == null ? "—" : formatPrice(live.marketValue)}</Td>
                  <Td>
                    {live?.cumulativeVolume == null ? "—" : formatInt(live.cumulativeVolume)}
                  </Td>
                  <Td>{formatPrice(position.stopPrice)}</Td>
                  <Td cls="text-dn">{formatPrice(risk)}</Td>
                  <Td>
                    {position.sessionsHeld} / {maxHold}
                  </Td>
                  <td className="py-2 text-[10px]">
                    <span
                      className={clsx(
                        "tag",
                        fresh
                          ? "tag-g"
                          : live?.freshness === "STALE"
                            ? "tag-w"
                            : "tag-r",
                      )}
                    >
                      {live?.freshness ?? "UNAVAILABLE"}
                    </span>
                    <div className="mt-1 whitespace-nowrap text-tx3">
                      {live?.quoteAgeMs == null
                        ? "No tick"
                        : `${formatDuration(live.quoteAgeMs)} ago`}
                    </div>
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
      <div
        className={clsx(
          "mx-4 mb-3 rounded-lg border border-line/80 bg-s2/30",
          "px-3 py-2 text-[10px] leading-relaxed text-tx3",
        )}
      >
        Position P&amp;L is marked against average entry and includes recorded entry costs; it is
        not today's P&amp;L. Quotes older than 30 seconds are marked stale and excluded from market
        value and P&amp;L totals. Missing quotes remain unavailable; no synthetic prices are
        displayed.
      </div>
    </div>
  );
}

function Journal({ trades }: { trades: PaperTrade[] }) {
  if (trades.length === 0) return <Empty title="No closed trades yet" />;
  return (
    <div className="overflow-x-auto px-4 pt-2 pb-4">
      <table className="w-full border-collapse text-xs" aria-label="Journal">
        <thead>
          <tr className="text-left text-[11px] text-tx3">
            <Th>Share</Th>
            <Th>Held</Th>
            <Th right>Entry → exit</Th>
            <Th>Why</Th>
            <Th right>Costs</Th>
            <Th right>Net P&amp;L</Th>
          </tr>
        </thead>
        <tbody>
          {trades.map((t) => (
            <tr key={t.id} className="border-t border-line">
              <td className="num py-1.5 font-semibold text-tx">
                {t.symbol} <span className="font-normal text-tx3">× {formatInt(t.quantity)}</span>
              </td>
              <td className="num text-tx2">
                {t.entryDate} → {t.exitDate} ({t.sessionsHeld})
              </td>
              <Td>
                {formatPrice(t.entryPrice)} → {formatPrice(t.exitPrice)}
              </Td>
              <td className="text-tx2">{label(ORDER_REASON, t.exitReason)}</td>
              <Td>{formatPrice(t.costs)}</Td>
              <Td cls={tone(t.netPnl)}>{formatPrice(t.netPnl)}</Td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

type SnapshotFeatures = Record<string, string | number | null>;

function snapshotFeatures(snapshot: PaperSignalSnapshot): SnapshotFeatures {
  try {
    const value: unknown = JSON.parse(snapshot.payload);
    return value && typeof value === "object" && !Array.isArray(value)
      ? (value as SnapshotFeatures)
      : {};
  } catch {
    return {};
  }
}

function SignalEvidence({ snapshots }: { snapshots: PaperSignalSnapshot[] }) {
  if (snapshots.length === 0) {
    return (
      <Empty title="No signal snapshots yet">
        <p className="m-0 text-xs">
          New paper BUY proposals will capture entry-time features here.
        </p>
      </Empty>
    );
  }
  return (
    <div className="overflow-x-auto px-4 pt-2 pb-4">
      <table className="w-full border-collapse text-xs" aria-label="Signal-time evidence">
        <thead>
          <tr className="text-left text-[11px] text-tx3">
            <Th>Signal</Th>
            <Th>Schema</Th>
            <Th right>RSI(14)</Th>
            <Th right>Volume ×</Th>
            <Th right>Rel. strength</Th>
            <Th>Market regime</Th>
            <Th>Trade link</Th>
          </tr>
        </thead>
        <tbody>
          {snapshots.map((snapshot) => {
            const f = snapshotFeatures(snapshot);
            return (
              <tr key={snapshot.orderId} className="border-t border-line">
                <td className="py-1.5">
                  <div className="font-semibold text-tx">{snapshot.orderId}</div>
                  <div className="num text-[10px] text-tx3">
                    {snapshot.signalDate} → {snapshot.fillDate}
                  </div>
                </td>
                <td className="num text-tx2">{snapshot.schemaVersion}</td>
                <Td>{typeof f.rsi14 === "number" ? f.rsi14.toFixed(1) : "—"}</Td>
                <Td>{typeof f.volumeRatio20 === "number" ? f.volumeRatio20.toFixed(2) : "—"}</Td>
                <Td>
                  {typeof f.relativeStrength20 === "number"
                    ? `${(f.relativeStrength20 * 100).toFixed(2)}%`
                    : "—"}
                </Td>
                <td className="text-tx2">
                  {typeof f.marketRegime === "string" ? f.marketRegime : "UNKNOWN"}
                </td>
                <td className="text-tx2">
                  {snapshot.tradeId === null ? "Not closed" : `Trade #${String(snapshot.tradeId)}`}
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>
      <p className="mt-2 mb-0 text-[11px] text-tx3">
        Captured at signal close and retained unchanged. Rejected, expired and unfilled proposals
        remain evidence records without a closed-trade link.
      </p>
    </div>
  );
}

function Rules({ account: a }: { account: PaperAccount }) {
  return (
    <div className="grid gap-4 px-4 pt-3 pb-4 lg:grid-cols-[1fr_1.4fr]">
      <dl
        className="m-0 grid grid-cols-[auto_1fr] gap-x-4 gap-y-1 text-xs"
        aria-label="Account rules"
      >
        <Rule name="Screen">{screenTitle(a.screen)}</Rule>
        <Rule name="Capital">{formatPrice(a.initialCapital)}</Rule>
        <Rule name="Positions">up to {a.maxPositions}</Rule>
        <Rule name="Risk per trade">{(a.riskPerTrade * 100).toFixed(2)}% of equity</Rule>
        <Rule name="Max position">{(a.maxPosition * 100).toFixed(0)}% of equity</Rule>
        <Rule name="Stop">{a.atrMultiple} × ATR(14)</Rule>
        <Rule name="Holding limit">{a.maxHoldSessions} sessions</Rule>
        <Rule name="Regime filter">
          {a.regimeFilter ? "on: buys only while Nifty 50 is above its 200-session average" : "off"}
        </Rule>
        <Rule name="Slippage">{a.slippageBps} bps</Rule>
        <Rule name="Started">{a.startedOn}</Rule>
      </dl>
      <section aria-label="Go-live criteria">
        <h3 className="mt-0 mb-1.5 text-[10px] font-semibold tracking-[.12em] text-tx3 uppercase">
          Go-live criteria
        </h3>
        <p className="m-0 text-xs leading-relaxed whitespace-pre-line text-tx2">
          {a.goLiveCriteria ?? "None recorded."}
        </p>
      </section>
    </div>
  );
}

const Th = ({ children, right }: { children: ReactNode; right?: boolean }) => (
  <th className={clsx("py-1 font-normal", right && "text-right")}>{children}</th>
);
const Td = ({ children, cls }: { children: ReactNode; cls?: string }) => (
  <td className={clsx("num text-right text-tx2", cls)}>{children}</td>
);
const Rule = ({ name, children }: { name: string; children: ReactNode }) => (
  <>
    <dt className="text-tx3">{name}</dt>
    <dd className="m-0 text-tx">{children}</dd>
  </>
);
