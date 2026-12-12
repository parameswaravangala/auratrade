import { useState } from "react";
import { z } from "zod";
import { useAccountAutonomy, usePaperSessionActivity } from "@/api/queries";
import type { AuditEntry, PaperActivityHealth, PaperOrder } from "@/api/schemas";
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
const evaluationOrderIds = z.array(z.number().int()).catch([]);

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
        <>
          {activity.data.health && <RuntimeStatus health={activity.data.health} />}
          <SessionEvents
            key={session}
            events={activity.data.events}
            orders={activity.data.orders}
            linkedOrders={activity.data.linkedOrders ?? []}
          />
        </>
      )}
    </section>
  );
}

function statusTime(value: string | null): string {
  if (!value) return "Unavailable";
  const time = new Date(value);
  return `${istDate(time)} ${istTime(time)} IST`;
}

function RuntimeStatus({ health }: { health: PaperActivityHealth }) {
  return (
    <dl aria-label="Current paper evaluation and feed status" className="flex flex-wrap gap-x-6 gap-y-3">
      <div>
        <dt>Account strategy</dt>
        <dd>
          {screenTitle(health.strategy)} · {health.accountStatus.toLowerCase()}
        </dd>
      </div>
      <div>
        <dt>Last account evaluation</dt>
        <dd>{statusTime(health.lastEvaluationAt)}</dd>
        {health.lastEvaluationSession && <dd>Data session {health.lastEvaluationSession}</dd>}
      </div>
      <div>
        <dt>Platform paper scheduler</dt>
        <dd>{health.schedulerStatus.toLowerCase()}</dd>
        <dd>Last checked {statusTime(health.lastSchedulerTrigger)}</dd>
        <dd>Next check {statusTime(health.nextScheduledCheck)}</dd>
      </div>
      <div>
        <dt>Platform paper run</dt>
        <dd>
          {health.lastRunStatus.toLowerCase()} · {statusTime(health.lastRunAt)}
        </dd>
      </div>
      <div>
        <dt>Platform quote feed</dt>
        <dd>{health.feedStatus.toLowerCase().replaceAll("_", " ")}</dd>
        <dd>Last tick {statusTime(health.lastFeedTick)}</dd>
      </div>
    </dl>
  );
}

function SessionEvents({
  events,
  orders,
  linkedOrders,
}: {
  events: AuditEntry[];
  orders: PaperOrder[];
  linkedOrders: PaperOrder[];
}) {
  const [symbol, setSymbol] = useState("");
  const [horizon, setHorizon] = useState("ALL");
  const [strategy, setStrategy] = useState("ALL");
  const [action, setAction] = useState("ALL");
  const buys = orders.filter((order) => order.side === "BUY");
  const filledEntries = buys.filter((order) => order.status === "FILLED").length;
  const waiting = orders.filter((order) => order.status === "APPROVED");
  const exits = orders.filter((order) => order.side === "SELL" && order.status === "FILLED");
  const stops = exits.filter((order) => order.reason === "STOP" || order.reason === "STOP_GAP").length;
  const orderById = new Map([...linkedOrders, ...orders].map((order) => [String(order.id), order] as const));
  const evaluations = new Map<string, AuditEntry>();
  for (const event of events) {
    if (event.action !== "PAPER_EVALUATED") continue;
    for (const list of [event.details.entryOrders, event.details.exitOrders]) {
      for (const id of evaluationOrderIds.parse(list)) {
        if (!evaluations.has(String(id))) evaluations.set(String(id), event);
      }
    }
  }
  const approvals = new Map<string, AuditEntry["details"]>();
  const filledExits = new Map<number, Set<string>>();
  const descriptions = events.map((event) => {
    const id = event.targetType === "PAPER_ORDER" ? (event.targetId ?? "") : "";
    const linkedEntry = event.details.entryOrderId;
    const evaluation =
      evaluations.get(id) ??
      (typeof linkedEntry === "number" ? evaluations.get(String(linkedEntry)) : undefined);
    if (id && event.action === "ORDER_APPROVED") approvals.set(id, event.details);
    if (
      id &&
      evaluation &&
      event.action === "ORDER_FILLED" &&
      (orderById.get(id)?.side ?? event.details.side) === "SELL"
    ) {
      const fills = filledExits.get(evaluation.id) ?? new Set<string>();
      fills.add(id);
      filledExits.set(evaluation.id, fills);
    }
    return describeEvent(event, orderById.get(id), evaluation);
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
                {" · "}
                {waitingFor(order, approvals.get(String(order.id)))}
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
            <option value="PAPER_RUNTIME">Feed and evaluation health</option>
            <option value="ACCOUNT_STATUS_CHANGED">Account status changes</option>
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
                <Evaluation
                  details={event.details}
                  orders={orderById}
                  exits={filledExits.get(event.id)?.size ?? 0}
                />
              ) : event.action === "RECOMMENDATION_DECISION_PREVIEW" ? (
                <RecommendationPreview details={event.details} />
              ) : event.action === "PAPER_RUNTIME" || event.action === "ACCOUNT_STATUS_CHANGED" ? (
                <RuntimeEvent event={event} />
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

function waitingFor(order: PaperOrder, approval: AuditEntry["details"] | undefined): string {
  if (
    approval?.entryRule === "BUY_STOP" &&
    typeof approval.conditionPrice === "number" &&
    typeof approval.entryCap === "number"
  ) {
    return `Trade at or above ${formatPrice(approval.conditionPrice)} · Fill cap ${formatPrice(approval.entryCap)} after slippage`;
  }
  if (order.sessionLimit && order.limitPrice !== null) {
    return `A live trade within ${formatPrice(order.limitPrice)} after slippage`;
  }
  return "Eligible session opening price";
}

function Evaluation({
  details,
  orders,
  exits,
}: {
  details: AuditEntry["details"];
  orders: ReadonlyMap<string, PaperOrder>;
  exits: number;
}) {
  const strategy = typeof details.strategy === "string" ? screenTitle(details.strategy) : "Paper strategy";
  const candidates = Array.isArray(details.candidates) ? (details.candidates as unknown[]) : [];
  const orderIds = [...new Set(evaluationOrderIds.parse(details.entryOrders))];
  const linked = orderIds.flatMap((id) => {
    const order = orders.get(String(id));
    return order ? [order] : [];
  });
  const waiting = linked.filter((order) => order.status === "APPROVED").length;
  const filled = linked.filter((order) => order.status === "FILLED").length;
  const unfilled = linked.filter((order) => order.status === "UNFILLED").length;
  const skipped = Object.entries(z.record(z.string(), z.number().int()).catch({}).parse(details.skipped));
  const skippedCount = skipped.reduce((total, [, count]) => total + count, 0);
  const expired = linked.filter((order) => order.status === "EXPIRED").length;
  return (
    <details>
      <summary>
        {strategy} · Swing evaluation
        {typeof details.evaluated === "number" &&
          (skippedCount
            ? ` · ${String(details.evaluated)} of ${String(details.evaluated + skippedCount)} stocks evaluated`
            : ` · ${String(details.evaluated)} stocks evaluated`)}
        {typeof details.matched === "number" && ` · ${String(details.matched)} matched`}
        {" · "}
        {orderIds.length} entry orders proposed
      </summary>
      {typeof details.reason === "string" && <p>{details.reason}</p>}
      {skipped.length > 0 && (
        <ul aria-label="Screen exclusions">
          {skipped.map(([reason, count]) => (
            <li key={reason}>
              {count} skipped · {reason.toLowerCase().replaceAll("_", " ")}
            </li>
          ))}
        </ul>
      )}
      {typeof details.session === "string" && <p>Signal session {details.session}</p>}
      {linked.length > 0 && (
        <p>
          Linked order outcomes · {waiting + filled + unfilled} approved · {waiting} waiting · {filled}{" "}
          {filled === 1 ? "entry" : "entries"} filled · {unfilled} unfilled
          {expired > 0 && ` · ${String(expired)} expired`}
          {exits > 0 && ` · ${String(exits)} linked exits filled this session`}
        </p>
      )}
      {linked.length < orderIds.length && (
        <p>{orderIds.length - linked.length} linked order states unavailable for this session</p>
      )}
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

function RuntimeEvent({ event }: { event: AuditEntry }) {
  const { details } = event;
  if (event.action === "ACCOUNT_STATUS_CHANGED") {
    return (
      <span>
        Account {typeof details.to === "string" ? details.to.toLowerCase() : "status changed"}
        {typeof details.note === "string" && details.note && ` · ${details.note}`}
      </span>
    );
  }
  if (details.kind === "EVALUATION") {
    const recovered = details.status === "RECOVERED";
    return (
      <span>
        {recovered ? "Account evaluation recovered" : "Account evaluation overdue at the market open"}
        {typeof details.dataSession === "string" && ` · Data session ${details.dataSession}`}
        {typeof details.platformRunStatus === "string" &&
          ` · Platform job ${details.platformRunStatus.toLowerCase()}`}
      </span>
    );
  }
  const status =
    typeof details.status === "string" ? details.status.toLowerCase().replaceAll("_", " ") : "unavailable";
  return (
    <span>
      Platform quote feed · {status}
      {typeof details.lastTickAt === "string" && ` · Last tick ${statusTime(details.lastTickAt)}`}
    </span>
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
