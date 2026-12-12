import { useState } from "react";
import { z } from "zod";
import { useAccountAutonomy, usePaperSessionActivity } from "@/api/queries";
import type { AuditEntry, PaperOrder } from "@/api/schemas";
import { formatPrice } from "@/lib/format";
import { ORDER_REASON } from "@/lib/paper";
import { label, screenTitle } from "@/lib/playbook";
import { istDate, istTime } from "@/lib/time";

const outcomes: Record<string, string> = {
  PROPOSED: "Proposed",
  NO_POSITION_SLOT: "No position slot",
  EXISTING_POSITION_OR_ORDER: "Existing position or order",
  PRICE_OR_ATR_UNAVAILABLE: "Price or volatility data unavailable",
  INVALID_RISK_LEVEL: "Invalid risk level",
  SIZE_BELOW_ONE_SHARE: "Position size below one share",
};

const recommendationPreview = z.object({
  decisions: z.array(
    z.object({
      candidate: z.object({
        recommendationId: z.number(),
        revision: z.number(),
        symbol: z.string(),
        strategy: z.string(),
        version: z.string(),
      }),
      outcome: z.string(),
      reason: z.string(),
    }),
  ),
});
const candidateSymbols = z.array(z.object({ symbol: z.string() }));

export function PaperActivity({ accountId }: { accountId: number }) {
  const [session, setSession] = useState(() => istDate(new Date()));
  const activity = usePaperSessionActivity(accountId, session);
  const autonomy = useAccountAutonomy(accountId);
  return (
    <section aria-label="Paper session activity" className="pt-stack">
      <label>
        Trading session{" "}
        <input
          type="date"
          value={session}
          onChange={(event) => {
            if (event.target.value) setSession(event.target.value);
          }}
        />
      </label>
      <p className="dd-note">
        {autonomy.data
          ? `Account mode now · ${autonomy.data.autonomous ? "Autonomous" : "Manual"}`
          : "Account mode unavailable"}
      </p>
      {activity.isPending && <p className="dd-note">Loading session activity…</p>}
      {activity.isError && (
        <p className="dd-error" role="alert">
          Session activity is unavailable.
        </p>
      )}
      {activity.data && (
        <SessionEvents key={session} events={activity.data.events} orders={activity.data.orders} />
      )}
    </section>
  );
}

function SessionEvents({ events, orders }: { events: AuditEntry[]; orders: PaperOrder[] }) {
  const [symbol, setSymbol] = useState("");
  const [horizon, setHorizon] = useState("ALL");
  const [strategy, setStrategy] = useState("ALL");
  const [action, setAction] = useState("ALL");
  const buys = orders.filter((order) => order.side === "BUY");
  const filledEntries = buys.filter((order) => order.status === "FILLED").length;
  const waiting = orders.filter((order) => order.status === "APPROVED");
  const exits = orders.filter((order) => order.side === "SELL" && order.status === "FILLED");
  const stops = exits.filter((order) => order.reason === "STOP").length;
  const orderById = new Map(orders.map((order) => [String(order.id), order] as const));
  const evaluations = new Map<string, AuditEntry>();
  for (const event of events) {
    if (event.action !== "PAPER_EVALUATED") continue;
    for (const list of [event.details.entryOrders, event.details.exitOrders]) {
      if (!Array.isArray(list)) continue;
      for (const id of list as unknown[]) {
        if (typeof id === "number" && !evaluations.has(String(id))) evaluations.set(String(id), event);
      }
    }
  }
  const descriptions = events.map((event) => {
    const id = event.targetType === "PAPER_ORDER" ? (event.targetId ?? "") : "";
    return describeEvent(event, orderById.get(id), evaluations.get(id));
  });
  const strategies = [...new Set(descriptions.flatMap((entry) => entry.strategies))].sort();
  const visible = descriptions.filter(
    (entry) =>
      (action === "ALL" || action === entry.event.action) &&
      (horizon === "ALL" || horizon === entry.horizon) &&
      (strategy === "ALL" || entry.strategies.includes(strategy)) &&
      (!symbol.trim() || entry.symbols.some((value) => value.includes(symbol.trim().toUpperCase()))),
  );
  return (
    <>
      <p>
        <b>
          {filledEntries} of {buys.length} entry orders filled
        </b>
        {" · "}
        {waiting.length} awaiting fill · {exits.length} exits filled
        {stops > 0 && ` (${String(stops)} stop-related)`}
      </p>
      {waiting.length > 0 && (
        <details>
          <summary>What pending orders are waiting for</summary>
          <ul>
            {waiting.map((order) => (
              <li key={order.id}>
                {order.symbol}
                {order.sessionLimit && order.limitPrice !== null
                  ? ` · A live trade within ${formatPrice(order.limitPrice)} after slippage`
                  : " · Eligible session opening price"}
              </li>
            ))}
          </ul>
        </details>
      )}
      <div role="group" aria-label="Activity filters">
        <label>
          Symbol{" "}
          <input
            value={symbol}
            onChange={(event) => {
              setSymbol(event.target.value);
            }}
          />
        </label>
        <label>
          Horizon{" "}
          <select
            value={horizon}
            onChange={(event) => {
              setHorizon(event.target.value);
            }}
          >
            <option value="ALL">All</option>
            <option value="SWING">Swing</option>
            <option value="INTRADAY">Intraday</option>
          </select>
        </label>
        <label>
          Strategy{" "}
          <select
            value={strategy}
            onChange={(event) => {
              setStrategy(event.target.value);
            }}
          >
            <option value="ALL">All</option>
            {strategies.map((value) => (
              <option key={value} value={value}>
                {screenTitle(value)}
              </option>
            ))}
          </select>
        </label>
        <label>
          Activity type{" "}
          <select
            value={action}
            onChange={(event) => {
              setAction(event.target.value);
            }}
          >
            <option value="ALL">All</option>
            <option value="PAPER_EVALUATED">Evaluations</option>
            <option value="RECOMMENDATION_DECISION_PREVIEW">Recommendation previews</option>
            <option value="ORDER_APPROVED">Approvals</option>
            <option value="ORDER_REJECTED">Rejections</option>
            <option value="ORDER_FILLED">Fills and exits</option>
            <option value="PAPER_TRIGGERED">Strategy triggers</option>
          </select>
        </label>
      </div>
      {visible.length === 0 ? (
        <p className="dd-note">
          {events.length === 0
            ? "No recorded strategy evaluations or order events for this session."
            : "No activity matches these filters."}
        </p>
      ) : (
        <ol aria-label="Session activity timeline">
          {visible.map(({ event, order }) => (
            <li key={event.id}>
              <time dateTime={event.at}>
                {istDate(new Date(event.at))} {istTime(new Date(event.at))} IST
              </time>
              {" · "}
              {event.action === "PAPER_EVALUATED" ? (
                <Evaluation details={event.details} />
              ) : event.action === "RECOMMENDATION_DECISION_PREVIEW" ? (
                <RecommendationPreview details={event.details} />
              ) : (
                <OrderEvent event={event} order={order} />
              )}
            </li>
          ))}
        </ol>
      )}
      {orders.some((order) => order.status === "UNFILLED" || order.status === "EXPIRED") && (
        <details>
          <summary>Orders that did not fill</summary>
          <ul>
            {orders
              .filter((order) => order.status === "UNFILLED" || order.status === "EXPIRED")
              .map((order) => (
                <li key={order.id}>
                  {order.symbol} · {order.status.toLowerCase()}
                  {order.statusNote && ` · ${order.statusNote}`}
                </li>
              ))}
          </ul>
        </details>
      )}
    </>
  );
}

function describeEvent(event: AuditEntry, order: PaperOrder | undefined, evaluation: AuditEntry | undefined) {
  const evidence = evaluation?.details ?? event.details;
  const preview = recommendationPreview.safeParse(evidence.preview);
  const strategies = preview.success
    ? preview.data.decisions.map(({ candidate }) => candidate.strategy)
    : typeof evidence.strategy === "string"
      ? [evidence.strategy]
      : [];
  const candidates = candidateSymbols.safeParse(evidence.candidates);
  const symbols = order
    ? [order.symbol]
    : preview.success
      ? preview.data.decisions.map(({ candidate }) => candidate.symbol)
      : candidates.success
        ? candidates.data.map(({ symbol }) => symbol)
        : typeof event.details.symbol === "string"
          ? [event.details.symbol]
          : [];
  return { event, order, strategies, symbols, horizon: evidence.horizon };
}

function Evaluation({ details }: { details: AuditEntry["details"] }) {
  const strategy = typeof details.strategy === "string" ? screenTitle(details.strategy) : "Paper strategy";
  const candidates = Array.isArray(details.candidates) ? (details.candidates as unknown[]) : [];
  const orderCount = Array.isArray(details.entryOrders) ? details.entryOrders.length : 0;
  return (
    <details>
      <summary>
        {strategy} · Swing evaluation
        {typeof details.evaluated === "number" && ` · ${String(details.evaluated)} stocks evaluated`}
        {typeof details.matched === "number" && ` · ${String(details.matched)} matched`}
        {" · "}
        {orderCount} entry orders proposed
      </summary>
      {typeof details.reason === "string" && <p>{details.reason}</p>}
      {typeof details.session === "string" && <p>Signal session {details.session}</p>}
      {candidates.length > 0 && (
        <ul>
          {candidates.map((item) => {
            if (typeof item !== "object" || item === null) return null;
            const candidate = item as Record<string, unknown>;
            if (typeof candidate.symbol !== "string" || typeof candidate.outcome !== "string") return null;
            return (
              <li key={candidate.symbol}>
                {candidate.symbol} · {outcomes[candidate.outcome] ?? candidate.outcome}
              </li>
            );
          })}
        </ul>
      )}
    </details>
  );
}

function OrderEvent({ event, order }: { event: AuditEntry; order?: PaperOrder }) {
  const symbol = order?.symbol ?? (typeof event.details.symbol === "string" ? event.details.symbol : "Order");
  const side = (order?.side ?? event.details.side) === "SELL" ? "exit" : "entry";
  const observed = typeof event.details.observedAt === "string" ? new Date(event.details.observedAt) : null;
  const observedTime = observed && !Number.isNaN(observed.getTime()) ? istTime(observed) : null;
  if (event.action === "PAPER_TRIGGERED") {
    return (
      <span>
        {symbol} {side} condition met
        {observedTime && ` · ${observedTime} IST`}
        {typeof event.details.reason === "string" && ` · ${event.details.reason}`}
        {typeof event.details.observation === "number" &&
          ` · Price ${formatPrice(event.details.observation)}`}
        {typeof event.details.conditionPrice === "number" &&
          ` · Condition ${formatPrice(event.details.conditionPrice)}`}
        {event.details.basis === "COMPLETED_DAILY_CLOSE" && " · Waiting for the next eligible open"}
      </span>
    );
  }
  if (event.action === "ORDER_FILLED") {
    return (
      <span>
        {symbol} {side} filled
        {typeof event.details.price === "number" && ` at ${formatPrice(event.details.price)}`}
        {typeof event.details.quantity === "number" && ` · ${String(event.details.quantity)} shares`}
        {typeof event.details.netPnl === "number" && ` · Realised ${formatPrice(event.details.netPnl)}`}
        {order?.side === "SELL" && ` · ${label(ORDER_REASON, order.reason)}`}
        {typeof event.details.basis === "string" && event.details.basis.startsWith("STRATEGY_") && (
          <>
            {observedTime && ` · Observed ${observedTime} IST`}
            {typeof event.details.observation === "number" && ` at ${formatPrice(event.details.observation)}`}
            {typeof event.details.conditionPrice === "number" &&
              ` · Condition ${formatPrice(event.details.conditionPrice)}`}
            {typeof event.details.entryOrderId === "number" &&
              ` · Entry order #${String(event.details.entryOrderId)}`}
          </>
        )}
        {event.details.basis === "LIVE_LIMIT_TRADE" &&
          observed &&
          !Number.isNaN(observed.getTime()) &&
          ` · Live trade observed at ${istTime(observed)} IST`}
        {event.details.basis === "EOD_OPEN_RECONCILIATION" &&
          " · Opening price recorded during EOD reconciliation"}
      </span>
    );
  }
  const status = event.action === "ORDER_APPROVED" ? "approved" : "rejected";
  return (
    <span>
      {symbol} {side} {status}
      {event.actor === "autonomous" && " automatically"}
      {typeof event.details.strategyVersion === "string" &&
        ` · Strategy version ${event.details.strategyVersion}`}
    </span>
  );
}

function RecommendationPreview({ details }: { details: AuditEntry["details"] }) {
  const preview = recommendationPreview.safeParse(details.preview);
  if (!preview.success) return <span>Recommendation preview · decision details unavailable</span>;
  const { decisions } = preview.data;
  const eligible = decisions.filter((decision) => decision.outcome === "ELIGIBLE_FOR_FURTHER_REVIEW").length;
  return (
    <details>
      <summary>
        Recommendation preview · {eligible} of {decisions.length} eligible for further review
      </summary>
      {decisions.length === 0 ? (
        <p>No published candidates were available to review.</p>
      ) : (
        <ul>
          {decisions.map(({ candidate, outcome, reason }) => (
            <li key={`${String(candidate.recommendationId)}:${String(candidate.revision)}`}>
              {candidate.symbol} · {candidate.strategy} {candidate.version} ·{" "}
              {outcome === "ELIGIBLE_FOR_FURTHER_REVIEW"
                ? "Paper preview only"
                : reason.replaceAll("_", " ").toLowerCase()}
            </li>
          ))}
        </ul>
      )}
    </details>
  );
}
