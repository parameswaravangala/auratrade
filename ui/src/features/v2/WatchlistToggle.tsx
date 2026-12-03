import { Check, Plus } from "lucide-react";
import { useState } from "react";
import {
  useAddToWatchlist,
  usePaperAccounts,
  useRemoveFromWatchlist,
  useWatchlist,
  type WatchlistSource,
} from "@/api/queries";
import type { PaperAccount } from "@/api/schemas";
import "./watchlist-v2.css";

/**
 * Adds a share to a paper account's watchlist (ADR 0075). With one account it is a single toggle;
 * with several, a small menu with one checkbox per account. Watchlists never place orders.
 */
export function WatchlistToggle({ symbol, from }: { symbol: string; from: WatchlistSource }) {
  const accounts = usePaperAccounts();
  const [open, setOpen] = useState(false);
  const active = (accounts.data ?? []).filter((a) => a.active);

  if (accounts.isPending)
    return (
      <button type="button" className="wl-toggle" disabled>
        <Plus size={14} /> Add to watchlist
      </button>
    );
  if (accounts.isError || active.length === 0)
    return (
      <button
        type="button"
        className="wl-toggle"
        disabled
        title={
          accounts.isError
            ? `Paper accounts could not be loaded: ${accounts.error.message}`
            : "Open a paper account first: each account has its own watchlist"
        }
      >
        <Plus size={14} /> Add to watchlist
      </button>
    );
  const only = active.length === 1 ? active[0] : undefined;
  if (only) return <SingleToggle account={only} symbol={symbol} from={from} />;
  return (
    <div className="wl-menu-wrap">
      <button
        type="button"
        className="wl-toggle"
        aria-expanded={open}
        aria-haspopup="true"
        onClick={() => {
          setOpen((o) => !o);
        }}
      >
        <Plus size={14} /> Watchlists
      </button>
      {open && (
        <div className="wl-menu" role="group" aria-label={`Watchlists for ${symbol}`}>
          {active.map((a) => (
            <AccountCheckbox key={a.id} account={a} symbol={symbol} from={from} />
          ))}
        </div>
      )}
    </div>
  );
}

function useMembership(account: PaperAccount, symbol: string, from: WatchlistSource) {
  const list = useWatchlist(account.id);
  const add = useAddToWatchlist();
  const remove = useRemoveFromWatchlist();
  const row = list.data?.items.find((i) => i.symbol === symbol);
  const busy = list.isPending || add.isPending || remove.isPending;
  const error = add.error ?? remove.error ?? list.error;
  const toggle = () => {
    if (row) remove.mutate({ accountId: account.id, instrumentId: row.instrumentId });
    else add.mutate({ accountId: account.id, symbol, from });
  };
  return { listed: row !== undefined, busy, error, toggle };
}

function SingleToggle(props: { account: PaperAccount; symbol: string; from: WatchlistSource }) {
  const { listed, busy, error, toggle } = useMembership(props.account, props.symbol, props.from);
  return (
    <span className="wl-single">
      <button
        type="button"
        className={listed ? "wl-toggle wl-on" : "wl-toggle"}
        disabled={busy}
        aria-pressed={listed}
        title={`${props.account.name}'s watchlist`}
        onClick={toggle}
      >
        {listed ? <Check size={14} /> : <Plus size={14} />}
        {listed ? "On watchlist" : "Add to watchlist"}
      </button>
      {error && (
        <small className="wl-error" role="alert">
          {error.message}
        </small>
      )}
    </span>
  );
}

function AccountCheckbox(props: { account: PaperAccount; symbol: string; from: WatchlistSource }) {
  const { listed, busy, error, toggle } = useMembership(props.account, props.symbol, props.from);
  return (
    <label className="wl-menu-row">
      <input type="checkbox" checked={listed} disabled={busy} onChange={toggle} />
      <span>{props.account.name}</span>
      {error && (
        <small className="wl-error" role="alert">
          {error.message}
        </small>
      )}
    </label>
  );
}
