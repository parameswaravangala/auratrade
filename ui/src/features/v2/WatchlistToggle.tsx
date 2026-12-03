import { Check, Plus } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import {
  useAddToWatchlist,
  usePaperAccounts,
  useRemoveFromWatchlist,
  useWatchlist,
  useWatchlists,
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
  return <AccountsMenu accounts={active} symbol={symbol} from={from} />;
}

function AccountsMenu(props: { accounts: PaperAccount[]; symbol: string; from: WatchlistSource }) {
  const { accounts, symbol, from } = props;
  // Open for one share only: when the page shows another share, the menu closes rather than
  // silently offering the new share's boxes under the same open menu.
  const [openFor, setOpenFor] = useState<string | null>(null);
  const open = openFor === symbol;
  const wrap = useRef<HTMLDivElement>(null);
  const lists = useWatchlists(accounts.map((a) => a.id));
  const known = lists.every((l) => l.isSuccess);
  const holding = lists.filter((l) => l.data?.items.some((i) => i.symbol === symbol)).length;

  useEffect(() => {
    if (!open) return;
    const onDown = (e: MouseEvent) => {
      if (wrap.current && !wrap.current.contains(e.target as Node)) setOpenFor(null);
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") setOpenFor(null);
    };
    document.addEventListener("mousedown", onDown);
    document.addEventListener("keydown", onKey);
    return () => {
      document.removeEventListener("mousedown", onDown);
      document.removeEventListener("keydown", onKey);
    };
  }, [open]);

  return (
    <div className="wl-menu-wrap" ref={wrap}>
      <button
        type="button"
        className={holding > 0 ? "wl-toggle wl-on" : "wl-toggle"}
        aria-expanded={open}
        aria-haspopup="true"
        onClick={() => {
          setOpenFor(open ? null : symbol);
        }}
      >
        {holding > 0 ? <Check size={14} /> : <Plus size={14} />}
        {known && holding > 0
          ? `On ${String(holding)} of ${String(accounts.length)} watchlists`
          : "Watchlists"}
      </button>
      {open && (
        <div className="wl-menu" role="group" aria-label={`Watchlists for ${symbol}`}>
          {accounts.map((a) => (
            <AccountCheckbox key={a.id} account={a} symbol={symbol} from={from} />
          ))}
        </div>
      )}
    </div>
  );
}

/**
 * One account's membership. `listed` is what the box shows: the server's answer, or while a
 * request runs, the state that request asks for (so the box does not snap back and look ignored).
 * Undefined while the list is loading or could not be read: then the truth is unknown.
 */
function useMembership(account: PaperAccount, symbol: string, from: WatchlistSource) {
  const list = useWatchlist(account.id);
  const add = useAddToWatchlist();
  const remove = useRemoveFromWatchlist();
  const row = list.data?.items.find((i) => i.symbol === symbol);
  const listed: boolean | undefined = add.isPending
    ? true
    : remove.isPending
      ? false
      : list.isSuccess
        ? row !== undefined
        : undefined;
  const busy = listed === undefined || add.isPending || remove.isPending;
  const error = add.error ?? remove.error ?? list.error;
  const toggle = () => {
    if (row) remove.mutate({ accountId: account.id, instrumentId: row.instrumentId });
    else add.mutate({ accountId: account.id, symbol, from });
  };
  return { listed, busy, error, toggle };
}

function SingleToggle(props: { account: PaperAccount; symbol: string; from: WatchlistSource }) {
  const { listed, busy, error, toggle } = useMembership(props.account, props.symbol, props.from);
  return (
    <span className="wl-single">
      <button
        type="button"
        className={listed ? "wl-toggle wl-on" : "wl-toggle"}
        disabled={busy}
        aria-pressed={listed ?? "mixed"}
        aria-busy={listed === undefined}
        title={`${props.account.name}'s watchlist`}
        onClick={toggle}
      >
        {listed ? <Check size={14} /> : <Plus size={14} />}
        {listed === undefined ? "Watchlist…" : listed ? "On watchlist" : "Add to watchlist"}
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
  const box = useRef<HTMLInputElement>(null);
  useEffect(() => {
    // Unknown is neither ticked nor empty: an empty box would claim the share is not listed.
    if (box.current) box.current.indeterminate = listed === undefined;
  }, [listed]);
  return (
    <label className="wl-menu-row">
      <input ref={box} type="checkbox" checked={listed ?? false} disabled={busy} onChange={toggle} />
      <span>{props.account.name}</span>
      {error && (
        <small className="wl-error" role="alert">
          {error.message}
        </small>
      )}
    </label>
  );
}
