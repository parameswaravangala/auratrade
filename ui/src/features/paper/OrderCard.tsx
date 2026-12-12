import { Link } from "@tanstack/react-router";
import clsx from "clsx";
import { useState, type ReactNode } from "react";
import { useDecide, usePaperStrategyPlans } from "@/api/queries";
import type { PaperOrder } from "@/api/schemas";
import { formatInt, formatPrice } from "@/lib/format";
import { approvalEdits, estimate, ORDER_REASON } from "@/lib/paper";
import { label } from "@/lib/playbook";

/**
 * One proposed order. Deciding takes two clicks: choose Approve or Reject, then confirm a sentence that
 * names the side, quantity and share. The decision is sent once; the backend records who and why.
 */
export function OrderCard({
  order: o,
  open,
  decider,
  selected,
  onToggle,
  extra,
  stockPage = "v1",
}: {
  order: PaperOrder;
  open: boolean;
  selected: boolean;
  onToggle: () => void;
  /** Who decides; asked in the confirmation, shared across cards and remembered in this browser. */
  decider: string;
  /** Extra facts shown under the estimate, such as the decision brief's liquidity check. */
  extra?: ReactNode;
  /** Where the share name links: the V1 dossier, or the V2 stock page. */
  stockPage?: "v1" | "v2";
}) {
  const [choice, setChoice] = useState<"approve" | "reject" | null>(null);
  const [note, setNote] = useState("");
  const [qtyText, setQtyText] = useState(String(o.quantity));
  const [limitText, setLimitText] = useState("");
  const [showPlans, setShowPlans] = useState(false);
  const [run, setRun] = useState<number | undefined>();
  const plans = usePaperStrategyPlans(o.id, showPlans && choice === "approve");
  const plan = plans.data?.find((candidate) => candidate.runId === run);
  const decide = useDecide();
  const what = `${o.side} ${formatInt(o.quantity)} ${o.symbol}`;
  const by = decider.trim();
  const est = estimate(o);
  const closed = !open;
  const edits = choice === "approve" ? approvalEdits(o, qtyText, limitText) : {};
  const invalid =
    "error" in edits
      ? edits.error
      : plan && Number(qtyText) > plan.maxShares
        ? `This plan allows up to ${String(plan.maxShares)} shares.`
        : null;
  const qty = "quantity" in edits && edits.quantity !== undefined ? edits.quantity : o.quantity;
  const limit = "limitPrice" in edits ? edits.limitPrice : undefined;
  const chosen = `${o.side} ${formatInt(qty)} ${o.symbol}`;
  const chosenEst = estimate(o, qty);

  return (
    <li
      className={clsx(
        "grid gap-2 rounded-xl border bg-s2/40 px-3 py-2.5",
        o.side === "BUY" ? "border-up/25" : "border-dn/30",
        selected && "outline-2 outline-offset-1 outline-a/60",
      )}
      aria-label={`Proposed ${what}`}
    >
      <div className="flex flex-wrap items-baseline gap-x-3 gap-y-1">
        <input
          type="checkbox"
          className="size-4 self-center accent-[var(--a)]"
          aria-label={`Select ${what}`}
          checked={selected}
          disabled={closed}
          onChange={onToggle}
        />
        <span className={clsx("tag", o.side === "BUY" ? "tag-g" : "tag-r")}>{o.side}</span>
        {stockPage === "v2" ? (
          <Link
            to="/v2/stocks/$symbol"
            params={{ symbol: o.symbol }}
            className="num text-base font-semibold text-tx hover:text-a"
          >
            {o.symbol}
          </Link>
        ) : (
          <Link
            to="/dossier"
            search={{ symbol: o.symbol }}
            className="num text-base font-semibold text-tx hover:text-a"
          >
            {o.symbol}
          </Link>
        )}
        <span className="num text-tx">× {formatInt(o.quantity)}</span>
        <span className="text-xs text-tx2">{label(ORDER_REASON, o.reason)}</span>
        {o.stopPrice !== null && (
          <span className="num text-xs text-tx2">stop {formatPrice(o.stopPrice)}</span>
        )}
        {o.score !== null && <span className="num text-xs text-tx3">score {o.score.toFixed(2)}</span>}
        <span className="num ml-auto text-[11px] text-tx3">signal {o.signalDate}</span>
      </div>
      <div className="num flex flex-wrap gap-x-4 gap-y-0.5 text-xs text-tx2" aria-label="Estimate">
        {est ? (
          <>
            <span>
              ref price <b className="font-medium text-tx">{formatPrice(est.price)}</b>
              <span className="text-tx3"> (close {o.signalDate}, sized from)</span>
            </span>
            <span>
              value about <b className="font-medium text-tx">{formatPrice(Math.round(est.value))}</b>
            </span>
            {est.riskToStop !== null && <span>risk to stop {formatPrice(Math.round(est.riskToStop))}</span>}
          </>
        ) : (
          <span className="text-tx3">no reference price from the backend</span>
        )}
        <span className="text-tx3">Planned session {o.fillDate} · simulated slippage applies</span>
      </div>
      {extra}
      {o.detail && <p className="m-0 text-xs text-tx2">{o.detail}</p>}

      {choice === null ? (
        <div className="flex items-center gap-2">
          <button
            type="button"
            className="btn"
            disabled={closed}
            onClick={() => {
              setChoice("approve");
            }}
          >
            Approve…
          </button>
          <button
            type="button"
            className="btn"
            disabled={closed}
            onClick={() => {
              setChoice("reject");
            }}
          >
            Reject…
          </button>
          {closed && <span className="text-[11px] text-tx3">The decision window has closed.</span>}
        </div>
      ) : (
        <form
          className="grid gap-2 rounded-lg border border-line2 bg-s1/60 p-2.5"
          aria-label={`Confirm ${choice}`}
          onSubmit={(e) => {
            e.preventDefault();
            if (closed || by === "" || invalid) return;
            decide.mutate({
              orderId: o.id,
              approve: choice === "approve",
              note: note.trim(),
              ...(choice === "approve" ? edits : {}),
              ...(choice === "approve" && plan ? { strategyRunId: plan.runId, quantity: qty } : {}),
            });
          }}
        >
          <p className="m-0 text-xs text-tx">
            {choice === "approve"
              ? `Approve ${chosen} on paper${
                  plan
                    ? ` using ${plan.strategy} ${plan.version} and its linked exit rules?`
                    : limit === undefined
                      ? ` at the ${o.fillDate} open?`
                      : ` on ${o.fillDate} when a live trade with simulated slippage is ${o.side === "BUY" ? "at or below" : "at or above"} ${formatPrice(limit)}?`
                }`
              : `Reject ${what}? It will not be traded.`}
          </p>
          {choice === "approve" && (
            <div className="flex flex-wrap items-end gap-3">
              {o.side === "BUY" ? (
                <label className="grid gap-1 text-[11px] text-tx3">
                  Quantity (1 to {formatInt(plan?.maxShares ?? o.quantity)})
                  <input
                    type="number"
                    inputMode="numeric"
                    min={1}
                    max={plan?.maxShares ?? o.quantity}
                    step={1}
                    className="num w-28 rounded-lg border border-line2 bg-s2 px-2 py-1.5 text-xs text-tx outline-none focus:border-a/60"
                    value={qtyText}
                    onChange={(e) => {
                      setQtyText(e.target.value);
                    }}
                  />
                </label>
              ) : (
                <span className="text-[11px] text-tx3">
                  A sell closes the whole position; its quantity is fixed.
                </span>
              )}
              <label className="grid gap-1 text-[11px] text-tx3">
                {o.side === "BUY" ? "Limit: highest price (optional)" : "Limit: lowest price (optional)"}
                <input
                  type="number"
                  inputMode="decimal"
                  min={0}
                  step={0.05}
                  disabled={plan !== undefined}
                  placeholder={o.referencePrice === null ? "" : o.referencePrice.toFixed(2)}
                  className="num w-32 rounded-lg border border-line2 bg-s2 px-2 py-1.5 text-xs text-tx outline-none focus:border-a/60"
                  value={limitText}
                  onChange={(e) => {
                    setLimitText(e.target.value);
                  }}
                />
              </label>
              {!plan && chosenEst && (
                <span className="num text-[11px] text-tx2" aria-label="Chosen size">
                  value about {formatPrice(Math.round(chosenEst.value))}
                  {chosenEst.riskToStop !== null &&
                    ` · risk to stop ${formatPrice(Math.round(chosenEst.riskToStop))}`}
                </span>
              )}
            </div>
          )}
          {choice === "approve" && o.side === "BUY" && stockPage === "v2" && (
            <div className="grid gap-2">
              {!showPlans ? (
                <button
                  type="button"
                  className="btn w-fit"
                  onClick={() => {
                    setShowPlans(true);
                  }}
                >
                  View strategy plans
                </button>
              ) : plans.isPending ? (
                <p className="text-xs text-tx2">Loading strategy plans…</p>
              ) : plans.isError ? (
                <p role="alert" className="text-xs text-dn">
                  Strategy plans unavailable.
                </p>
              ) : plans.data.length ? (
                <label className="grid gap-1 text-xs text-tx2">
                  Execution plan
                  <select
                    className="w-fit rounded-lg border border-line2 bg-s2 p-2"
                    value={run ?? ""}
                    onChange={(e) => {
                      const id = Number(e.target.value);
                      const selectedPlan = plans.data.find((candidate) => candidate.runId === id);
                      setRun(selectedPlan?.runId);
                      setLimitText("");
                      if (selectedPlan)
                        setQtyText(String(Math.min(Number(qtyText) || o.quantity, selectedPlan.maxShares)));
                    }}
                  >
                    <option value="">Standard paper order</option>
                    {plans.data.map((candidate) => (
                      <option key={candidate.runId} value={candidate.runId}>
                        {candidate.strategy} {candidate.version} · run {candidate.runId}
                      </option>
                    ))}
                  </select>
                </label>
              ) : (
                <p className="text-xs text-tx2">No matching completed swing plans for this order.</p>
              )}
              {plan && (
                <p className="m-0 text-xs text-tx2">
                  {plan.entryRule === "BUY_STOP"
                    ? `Buy stop ${formatPrice(plan.entry)}`
                    : "Next session open"}
                  {` · Cap ${formatPrice(plan.entryCap)} · Stop ${formatPrice(plan.stop)}`}
                  {plan.targets.length > 0 && ` · Targets ${plan.targets.map(formatPrice).join(", ")}`}
                  {plan.invalidation !== null &&
                    ` · Exit at the next open after a close below ${formatPrice(plan.invalidation)}`}
                  {` · Entry window ends ${plan.lastEntrySession}`}
                </p>
              )}
            </div>
          )}
          {choice === "approve" && limit !== undefined && (
            <p className="m-0 text-[11px] text-tx3">
              A limit order waits for an eligible live trade on {o.fillDate} within your limit after simulated
              slippage. An order without a limit uses the session open.
            </p>
          )}
          <label className="grid gap-1 text-[11px] text-tx3">
            Decided as (the signed-in user)
            <input
              className="num w-56 rounded-lg border border-line2 bg-s2 px-2 py-1.5 text-xs text-tx outline-none focus:border-a/60"
              value={decider}
              readOnly
              aria-readonly="true"
            />
          </label>
          <label className="grid gap-1 text-[11px] text-tx3">
            Why (optional, kept in the journal)
            <textarea
              className="min-h-12 rounded-lg border border-line2 bg-s2 px-2 py-1.5 text-xs text-tx outline-none focus:border-a/60"
              value={note}
              maxLength={500}
              onChange={(e) => {
                setNote(e.target.value);
              }}
            />
          </label>
          <div className="flex items-center gap-2">
            <button
              type="submit"
              className={clsx("btn", choice === "approve" && "btn-pri")}
              disabled={decide.isPending || closed || by === "" || invalid !== null}
            >
              {decide.isPending ? "Sending…" : choice === "approve" ? `Approve ${chosen}` : `Reject ${what}`}
            </button>
            <button
              type="button"
              className="btn"
              disabled={decide.isPending}
              onClick={() => {
                setChoice(null);
                decide.reset();
              }}
            >
              Cancel
            </button>
            {invalid ? (
              <span className="text-[11px] text-warn">{invalid}</span>
            ) : (
              by === "" && <span className="text-[11px] text-warn">Sign in again to decide.</span>
            )}
          </div>
          {decide.isError && (
            <div role="alert" className="text-xs text-dn">
              {decide.error.message}
            </div>
          )}
        </form>
      )}
    </li>
  );
}
