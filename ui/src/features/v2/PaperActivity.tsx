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
      {activity.data && <SessionEvents events={activity.data.events} orders={activity.data.orders} />}
    </section>
  );
}

function SessionEvents({ events, orders }: { events: AuditEntry[]; orders: PaperOrder[] }) {
  const buys = orders.filter((order) => order.side === "BUY");
  const filledEntries = buys.filter((order) => order.status === "FILLED").length;
  const waiting = orders.filter((order) => order.status === "APPROVED");
  const exits = orders.filter((order) => order.side === "SELL" && order.status === "FILLED");
  const stops = exits.filter((order) => order.reason === "STOP").length;
  const orderById = new Map(orders.map((order) => [String(order.id), order] as const));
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
      {events.length === 0 ? (
        <p className="dd-note">No recorded strategy evaluations or order events for this session.</p>
      ) : (
        <ol aria-label="Session activity timeline">
          {events.map((event) => (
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
                <OrderEvent event={event} order={orderById.get(event.targetId ?? "")} />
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
  const side = order?.side === "SELL" ? "exit" : "entry";
  if (event.action === "ORDER_FILLED") {
    return (
      <span>
        {symbol} {side} filled
        {typeof event.details.price === "number" && ` at ${formatPrice(event.details.price)}`}
        {order?.side === "SELL" && ` · ${label(ORDER_REASON, order.reason)}`}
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
