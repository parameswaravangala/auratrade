import { ShoppingCart, X } from "lucide-react";
import { useState } from "react";
import { useManualBuyPreview, usePaperAccounts, usePlaceManualBuy } from "@/api/queries";
import type { ManualBuyPreview } from "@/api/schemas";
import { formatPrice } from "@/lib/format";
import "./paper-buy.css";

/**
 * A manual paper BUY (ADR 0081). Like the watchlist toggle, it lists the paper accounts and the
 * owner picks one (or the account is given, on that account's watchlist). Java sizes the order by
 * the account's rules and says what blocks it; the owner may lower the quantity and add a limit
 * price. The order is approved at once and fills at the next open. Paper only: no broker order.
 */
export function PaperBuyButton({ symbol, accountId }: { symbol: string; accountId?: number }) {
  const [open, setOpen] = useState(false);
  return (
    <span className="pb-wrap">
      <button
        type="button"
        className="pb-button"
        aria-expanded={open}
        onClick={() => {
          setOpen((o) => !o);
        }}
      >
        <ShoppingCart size={14} /> Buy (paper)
      </button>
      {open && (
        <BuyPanel
          symbol={symbol}
          fixedAccount={accountId}
          onClose={() => {
            setOpen(false);
          }}
        />
      )}
    </span>
  );
}

function BuyPanel(props: { symbol: string; fixedAccount?: number | undefined; onClose: () => void }) {
  const accounts = usePaperAccounts();
  const active = (accounts.data ?? []).filter((a) => a.active);
  const [chosen, setChosen] = useState<number | null>(props.fixedAccount ?? null);
  const accountId = chosen ?? (active.length === 1 ? (active[0]?.id ?? null) : null);
  return (
    <div className="pb-panel" role="dialog" aria-label={`Paper buy ${props.symbol}`}>
      <div className="pb-head">
        <b>Paper buy {props.symbol}</b>
        <button type="button" className="pb-close" aria-label="Close" onClick={props.onClose}>
          <X size={14} />
        </button>
      </div>
      {props.fixedAccount === undefined && active.length === 1 && (
        <p className="pb-one-account">
          <span className="pb-muted">Account</span> {active[0]?.name}
        </p>
      )}
      {props.fixedAccount === undefined && active.length !== 1 && (
        <fieldset className="pb-accounts">
          <legend>Account</legend>
          {accounts.isPending && <span className="pb-muted">Loading accounts…</span>}
          {accounts.isError && <span className="pb-error">{accounts.error.message}</span>}
          {accounts.data && active.length === 0 && (
            <span className="pb-muted">Open a paper account first.</span>
          )}
          {active.map((a) => (
            <label key={a.id} className="pb-account">
              <input
                type="radio"
                name={`pb-account-${props.symbol}`}
                checked={accountId === a.id}
                onChange={() => {
                  setChosen(a.id);
                }}
              />
              <span>{a.name}</span>
              <small className="pb-muted">{a.screen}</small>
            </label>
          ))}
        </fieldset>
      )}
      {accountId !== null && <Order key={accountId} accountId={accountId} symbol={props.symbol} />}
      <p className="pb-muted pb-foot">Paper only: no order is sent to a broker.</p>
    </div>
  );
}

function Order({ accountId, symbol }: { accountId: number; symbol: string }) {
  const preview = useManualBuyPreview(accountId, symbol);
  if (preview.isPending) return <p className="pb-muted">Sizing the order…</p>;
  if (preview.isError)
    return (
      <div role="alert">
        <p className="pb-error">Order sizing unavailable. {preview.error.message}</p>
        <button type="button" className="retryLoad" onClick={() => void preview.refetch()}>
          Retry preview
        </button>
      </div>
    );
  return <OrderForm p={preview.data} />;
}

function OrderForm({ p }: { p: ManualBuyPreview }) {
  const place = usePlaceManualBuy();
  const [qty, setQty] = useState(String(p.suggestedQuantity));
  const [limit, setLimit] = useState("");
  const [accepted, setAccepted] = useState(false);
  const quantity = Number(qty);
  const limitPrice = limit.trim() === "" ? null : Number(limit);
  const qtyOk = Number.isInteger(quantity) && quantity >= 1 && quantity <= p.suggestedQuantity;
  const limitOk = limitPrice === null || (Number.isFinite(limitPrice) && limitPrice > 0);
  const blocked = p.blockers.length > 0;
  const canPlace = !blocked && qtyOk && limitOk && (p.warnings.length === 0 || accepted) && !place.isPending;

  if (place.isSuccess) {
    const o = place.data;
    return (
      <p className="pb-ok" role="status">
        Order #{o.id} approved: {o.approvedQuantity ?? o.quantity} {o.symbol} at the open on {o.fillDate}
        {o.limitPrice !== null && <>, limit {formatPrice(o.limitPrice)}</>}.
      </p>
    );
  }
  return (
    <div className="pb-order">
      <dl className="pb-facts">
        <dt>Fills</dt>
        <dd>at the open on {p.fillDate} (decide before 09:15 IST)</dd>
        <dt>Close {p.signalDate}</dt>
        <dd>{p.referencePrice === null ? "—" : formatPrice(p.referencePrice)}</dd>
        <dt>Stop</dt>
        <dd>
          {p.stopPrice === null ? "—" : formatPrice(p.stopPrice)}{" "}
          <span className="pb-muted">
            ({p.atrMultiple} x ATR {p.atr === null ? "—" : formatPrice(p.atr)})
          </span>
        </dd>
        <dt>Suggested</dt>
        <dd>
          {p.suggestedQuantity} shares{" "}
          <span className="pb-muted">
            (least of risk {p.byRisk}, position cap {p.byPositionCap}, cash {p.byCash})
          </span>
        </dd>
        <dt>Account</dt>
        <dd>
          {p.accountName}: {p.freeSlots} free slot{p.freeSlots === 1 ? "" : "s"}, cash{" "}
          {formatPrice(p.cashAvailable)} uncommitted
        </dd>
      </dl>
      {p.blockers.map((b) => (
        <p key={b} className="pb-error" role="alert">
          Blocked: {b}
        </p>
      ))}
      {!blocked && (
        <>
          <div className="pb-inputs">
            <label>
              Quantity
              <input
                type="number"
                min={1}
                max={p.suggestedQuantity}
                step={1}
                value={qty}
                onChange={(e) => {
                  setQty(e.target.value);
                }}
              />
            </label>
            <label>
              Limit price (optional)
              <input
                type="number"
                min={0}
                step="0.05"
                value={limit}
                placeholder="market at the open"
                onChange={(e) => {
                  setLimit(e.target.value);
                }}
              />
            </label>
          </div>
          {!qtyOk && <p className="pb-error">Quantity must be 1 to {p.suggestedQuantity}.</p>}
          {qtyOk && p.referencePrice !== null && p.stopPrice !== null && (
            <p className="pb-muted">
              About {formatPrice(quantity * p.referencePrice)} at the last close; risk to the stop about{" "}
              {formatPrice(quantity * (p.referencePrice - p.stopPrice))}.
            </p>
          )}
          {p.warnings.map((w) => (
            <p key={w} className="pb-warn">
              {w}
            </p>
          ))}
          {p.warnings.length > 0 && (
            <label className="pb-accept">
              <input
                type="checkbox"
                checked={accepted}
                onChange={(e) => {
                  setAccepted(e.target.checked);
                }}
              />
              Buy anyway
            </label>
          )}
          <button
            type="button"
            className="pb-place"
            disabled={!canPlace}
            onClick={() => {
              place.mutate({ accountId: p.accountId, symbol: p.symbol, quantity, limitPrice });
            }}
          >
            {place.isPending
              ? "Placing…"
              : `Place paper buy of ${qtyOk ? String(quantity) : "?"} ${p.symbol}`}
          </button>
          {place.isError && (
            <p className="pb-error" role="alert">
              {place.error.message}
            </p>
          )}
        </>
      )}
    </div>
  );
}
