import { getRouteApi } from "@tanstack/react-router";
import clsx from "clsx";
import { useState } from "react";
import { useDecisionBrief, useFreshness, usePaperAccount, usePaperAccounts } from "@/api/queries";
import type { DecisionBrief, DecisionBriefOrder, PaperOrder } from "@/api/schemas";
import { formatInt, formatPct, formatPrice } from "@/lib/format";
import { byFillDate, decisionDeadline, rememberDecider, rememberedDecider, timeLeft } from "@/lib/paper";
import { istDayMonth, istHm } from "@/lib/time";
import { pickAccount, useNow } from "@/features/paper/account";
import { AccountPicker } from "@/features/paper/AccountPicker";
import { BulkDecision } from "@/features/paper/BulkDecision";
import { OrderCard } from "@/features/paper/OrderCard";
import "./decision-desk-v2.css";

const route = getRouteApi("/v2-layout/v2/decision-desk");

/** Whole rupees with the sign in front: "-₹611", "₹1,54,812". */
const rupees = (n: number | null) =>
  n === null ? "—" : `${n < 0 ? "-" : ""}₹${formatInt(Math.abs(Math.round(n)))}`;
const pct = (n: number | null, digits = 1) => (n === null ? "—" : formatPct(n, digits));

/**
 * The morning decision desk (MVP slice 4, B-045, B-052): everything needed to decide the paper
 * account's proposals before 09:15 IST on one screen. The backend computes the batch totals, the
 * liquidity check and the distance to each stop; this screen only shows them. Every order is still
 * decided by a person (ADR 0005, 0024); nothing is ticked or approved for you.
 */
export function DecisionDeskV2() {
  const search = route.useSearch();
  const navigate = route.useNavigate();
  const accounts = usePaperAccounts();
  const account = pickAccount(accounts.data, search.account);
  const view = usePaperAccount(account?.id);
  const brief = useDecisionBrief(account?.id);
  const freshness = useFreshness();
  const now = useNow();
  const [decider, setDecider] = useState(rememberedDecider);
  const [ticked, setTicked] = useState<ReadonlySet<number>>(new Set());
  const onDecider = (name: string) => {
    setDecider(name);
    rememberDecider(name.trim());
  };
  const toggle = (ids: number[], on: boolean) => {
    setTicked((prev) => {
      const next = new Set(prev);
      for (const id of ids) {
        if (on) next.add(id);
        else next.delete(id);
      }
      return next;
    });
  };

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
        <h1 className="dd-title">Decision Desk</h1>
        <p className="dd-card dd-note">
          No paper account yet. An account needs its go-live criteria written first (ADR 0005); open one with
          POST /api/v1/paper/accounts (dev profile).
        </p>
      </div>
    );

  const proposed = view.data?.proposed ?? [];
  const isOpen = (o: PaperOrder) => timeLeft(decisionDeadline(o), now) !== null;
  const selected = proposed.filter((o) => ticked.has(o.id) && isOpen(o));
  const lines = new Map((brief.data?.orders ?? []).map((l) => [l.orderId, l]));
  const deadline = brief.data?.decideBy ? new Date(brief.data.decideBy) : null;
  const left = deadline ? timeLeft(deadline, now) : null;

  return (
    <div className="dd-root">
      <header className="dd-header">
        <div>
          <h1 className="dd-title">Decision Desk</h1>
          <p className="dd-note">Paper only · you decide every order · no broker is connected</p>
        </div>
        <AccountPicker
          accounts={accounts.data}
          current={account}
          onSelect={(id) => void navigate({ search: { account: id } })}
        />
      </header>

      <section className="dd-strip" aria-label="Before you decide">
        <Fact label="Decide by">
          {deadline ? (
            <>
              <b>
                {istDayMonth(deadline)} {istHm(deadline)} IST
              </b>
              <span className={clsx(left ? "dd-warn" : "dd-down")}>
                {left ?? "window closed; open proposals will expire"}
              </span>
            </>
          ) : (
            <span className="dd-muted">nothing to decide</span>
          )}
        </Fact>
        <Fact label="Data">
          {freshness.data ? (
            <>
              <b>session {freshness.data.latestSession ?? "none"}</b>
              <span
                className={clsx(
                  freshness.data.sessionsBehind === 0
                    ? "dd-up"
                    : freshness.data.sessionsBehind === null
                      ? "dd-muted"
                      : "dd-warn",
                )}
              >
                {freshness.data.sessionsBehind === null
                  ? "freshness unknown"
                  : freshness.data.sessionsBehind === 0
                    ? "up to date"
                    : `${String(freshness.data.sessionsBehind)} session(s) behind`}
              </span>
            </>
          ) : (
            <span className="dd-muted">{freshness.isError ? "freshness unavailable" : "checking…"}</span>
          )}
        </Fact>
        <Fact label="Equity at last close">
          <b>{brief.data ? rupees(brief.data.equity) : "—"}</b>
          <span className="dd-muted">cash {brief.data ? rupees(brief.data.cash) : "—"}</span>
        </Fact>
      </section>

      {brief.isError && (
        <p className="dd-card dd-error" role="alert">
          The decision brief could not be loaded: {brief.error.message}
        </p>
      )}
      {brief.data && <BatchTotals brief={brief.data} />}
      {brief.data && brief.data.warnings.length > 0 && (
        <ul className="dd-card dd-warnings" aria-label="Warnings">
          {brief.data.warnings.map((w, i) => (
            <li key={`${w.code}-${String(i)}`}>
              <span className="dd-code">{w.code.replaceAll("_", " ").toLowerCase()}</span> {w.message}
            </li>
          ))}
        </ul>
      )}

      <div className="dd-grid">
        <section className="dd-card" aria-label="Proposals">
          <h2 className="dd-h2">
            Proposals <span className="dd-muted">{formatInt(proposed.length)}</span>
          </h2>
          <BulkDecision
            selected={selected}
            decider={decider}
            onDecider={onDecider}
            onClear={() => {
              setTicked(new Set());
            }}
            onDecided={(ids) => {
              toggle(ids, false);
            }}
          />
          {view.isPending ? (
            <p className="dd-note">Loading proposals…</p>
          ) : view.isError ? (
            <p className="dd-error" role="alert">
              Proposals could not be loaded: {view.error.message}
            </p>
          ) : proposed.length === 0 ? (
            <p className="dd-note">
              Nothing to decide. The paper job proposes orders after the evening candles (from 20:15 IST):
              sells for stops and holding limits, buys for free slots. They wait here until 09:15 IST on the
              fill date.
            </p>
          ) : (
            byFillDate(proposed).map((g) => {
              const open = g.orders.every(isOpen);
              return (
                <section key={g.fillDate} aria-label={`Orders for ${g.fillDate}`} className="dd-group">
                  <h3 className="dd-h3">
                    <input
                      type="checkbox"
                      aria-label={`Select all ${String(g.orders.length)} for ${g.fillDate}`}
                      disabled={!open}
                      checked={open && g.orders.every((o) => ticked.has(o.id))}
                      onChange={(e) => {
                        toggle(
                          g.orders.map((o) => o.id),
                          e.target.checked,
                        );
                      }}
                    />
                    For the open on {g.fillDate}
                  </h3>
                  <ol className="dd-orders">
                    {g.orders.map((o) => (
                      <OrderCard
                        key={o.id}
                        order={o}
                        open={isOpen(o)}
                        decider={decider}
                        onDecider={onDecider}
                        selected={ticked.has(o.id)}
                        onToggle={() => {
                          toggle([o.id], !ticked.has(o.id));
                        }}
                        extra={<OrderFacts line={lines.get(o.id)} />}
                        stockPage="v2"
                      />
                    ))}
                  </ol>
                </section>
              );
            })
          )}
        </section>

        <section className="dd-card" aria-label="Open positions">
          <h2 className="dd-h2">
            Open positions <span className="dd-muted">closest to stop first</span>
          </h2>
          {!brief.data ? (
            <p className="dd-note">{brief.isPending ? "Loading…" : "—"}</p>
          ) : brief.data.positions.length === 0 ? (
            <p className="dd-note">No open positions.</p>
          ) : (
            <table className="dd-table">
              <thead>
                <tr>
                  <th scope="col">Share</th>
                  <th scope="col">Qty</th>
                  <th scope="col">Close</th>
                  <th scope="col">Stop</th>
                  <th scope="col">To stop</th>
                  <th scope="col">P&amp;L</th>
                  <th scope="col">Held</th>
                </tr>
              </thead>
              <tbody>
                {brief.data.positions.map((p) => (
                  <tr key={p.symbol}>
                    <th scope="row">
                      {p.symbol}
                      {p.exitProposed && <span className="dd-pill">exit proposed</span>}
                    </th>
                    <td>{formatInt(p.quantity)}</td>
                    <td>{p.lastClose === null ? "—" : formatPrice(p.lastClose)}</td>
                    <td>{formatPrice(p.stopPrice)}</td>
                    <td
                      className={clsx(
                        p.distanceToStopPct !== null && p.distanceToStopPct < 3 && "dd-warn",
                        p.distanceToStopPct !== null && p.distanceToStopPct <= 0 && "dd-down",
                      )}
                    >
                      {pct(p.distanceToStopPct)}
                    </td>
                    <td
                      className={clsx(
                        p.unrealisedPnl !== null && (p.unrealisedPnl >= 0 ? "dd-up" : "dd-down"),
                      )}
                    >
                      {rupees(p.unrealisedPnl)}
                    </td>
                    <td>{formatInt(p.sessionsHeld)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
          <p className="dd-note">
            Values use the last stored close ({brief.data?.dataAsOf ?? "none"}). P&amp;L is after entry costs.
          </p>
        </section>
      </div>
    </div>
  );
}

function Fact({ label, children }: { label: string; children: React.ReactNode }) {
  return (
    <div className="dd-fact">
      <span className="dd-label">{label}</span>
      {children}
    </div>
  );
}

/**
 * What the next fills do: orders already approved plus every proposal, as if all were approved.
 * Estimates from the signal-day close.
 */
function BatchTotals({ brief }: { brief: DecisionBrief }) {
  const t = brief.totals;
  const waiting = brief.orders.filter((o) => o.status === "APPROVED");
  return (
    <>
      <section className="dd-totals" aria-label="After the next fills">
        <Total label="Buys" value={rupees(t.buyValue)} sub={`${String(t.buys)} order(s)`} />
        <Total label="Sells" value={rupees(t.sellValue)} sub={`${String(t.sells)} order(s)`} />
        <Total
          label="Risk added"
          value={rupees(t.riskAdded)}
          sub={`${pct(t.riskAddedPctOfEquity, 2)} of equity`}
        />
        <Total
          label="Cash after fills"
          value={rupees(t.cashAfter)}
          sub={`costs about ${rupees(t.estimatedCosts)}`}
          tone={t.cashAfter < 0 ? "down" : undefined}
        />
        <Total label="Invested after" value={pct(t.investedPctAfter)} sub="of equity" />
        <Total
          label="Positions"
          value={`${String(t.positionsNow)} → ${String(t.positionsAfter)}`}
          sub={`of ${String(t.maxPositions)} slots`}
          tone={t.positionsAfter > t.maxPositions ? "down" : undefined}
        />
      </section>
      <p className="dd-note" aria-label="What the totals include">
        Totals after the next fills:{" "}
        {t.approved > 0
          ? `${String(t.approved)} approved order(s) waiting to fill`
          : "no approved orders waiting"}
        {t.buys + t.sells - t.approved > 0 ? `, plus every proposal as if approved` : ""}.
        {waiting.length > 0 &&
          ` Waiting to fill: ${waiting.map((o) => `${o.side} ${formatInt(o.quantity)} ${o.symbol}`).join(", ")}.`}
      </p>
    </>
  );
}

function Total(props: { label: string; value: string; sub: string; tone?: "down" }) {
  return (
    <div className="dd-card dd-total">
      <span className="dd-label">{props.label}</span>
      <b className={clsx(props.tone === "down" && "dd-down")}>{props.value}</b>
      <span className="dd-muted">{props.sub}</span>
    </div>
  );
}

/** The brief's facts for one order: risk share of equity and size against traded value. */
function OrderFacts({ line }: { line: DecisionBriefOrder | undefined }) {
  if (!line) return null;
  return (
    <div className="dd-facts" aria-label="Brief">
      {line.riskPctOfEquity !== null && <span>risk {pct(line.riskPctOfEquity, 2)} of equity</span>}
      {line.estimatedCosts !== null && <span>costs about {rupees(line.estimatedCosts)}</span>}
      {line.pctOfTradedValue === null ? (
        <span className="dd-muted">liquidity not checked (under 20 sessions stored)</span>
      ) : (
        <span className={clsx(line.large && "dd-warn")}>
          {pct(line.pctOfTradedValue, 2)} of 20-session avg traded value
          {line.avgTradedValue !== null && ` (${rupees(line.avgTradedValue)}/day)`}
          {line.large && " · large for this share"}
        </span>
      )}
    </div>
  );
}
