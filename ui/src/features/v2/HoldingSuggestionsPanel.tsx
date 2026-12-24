import { Link } from "@tanstack/react-router";
import { useHoldingSuggestions, usePaperAccounts } from "@/api/queries";
import type { HoldingSuggestions, PaperAccount } from "@/api/schemas";
import { formatInt, formatPrice } from "@/lib/format";
import { istDate, istHm } from "@/lib/time";

type Row = HoldingSuggestions["suggestions"][number];

const ORDER = ["EXIT", "REDUCE", "REVIEW", "ADD", "HOLD"] as const;
const WHAT: Record<Row["action"], (r: Row) => string> = {
  ADD: (r) => `Consider adding up to ${formatInt(r.quantity)}`,
  HOLD: () => "Keep",
  REDUCE: (r) => `Consider selling ${formatInt(r.quantity)}`,
  EXIT: (r) => `Consider selling all ${formatInt(r.quantity)}`,
  REVIEW: () => "Check it yourself",
};
const TONE: Partial<Record<Row["action"], string>> = { ADD: "text-up", REDUCE: "text-dn", EXIT: "text-dn" };

/** Per holding: add, keep, reduce or exit, from news, price and the account's own limits. It places no order. */
export function HoldingSuggestionsPanel() {
  const accounts = usePaperAccounts().data?.filter((a) => a.active) ?? [];
  if (accounts.length === 0) return null;
  return (
    <section className="or-panel or-compare" aria-label="Your holdings">
      <header>
        <b>Your holdings: what the news and prices suggest</b>
        <span className="or-panel-note">Paper only · fixed rules, not validated · no orders placed</span>
      </header>
      {accounts.map((a) => (
        <AccountSuggestions key={a.id} account={a} />
      ))}
    </section>
  );
}

function AccountSuggestions({ account }: { account: PaperAccount }) {
  const q = useHoldingSuggestions(account.id);
  if (q.isPending) return <p className="or-panel-note">{account.name}: loading.</p>;
  if (q.isError) {
    return <p className="or-panel-note">{account.name}: suggestions could not be loaded.</p>;
  }
  const rows = [...q.data.suggestions].sort((a, b) => ORDER.indexOf(a.action) - ORDER.indexOf(b.action));
  if (rows.length === 0) {
    return <p className="or-panel-note">{account.name} holds no shares, so there is nothing to suggest.</p>;
  }
  return (
    <>
      {q.data.newsReceivedAt === null && (
        <p className="or-panel-note">
          No company news has been received yet, so only prices and stops are considered.
        </p>
      )}
      <table aria-label={`Suggestions for ${account.name}`}>
        <caption className="or-panel-note">
          {account.name} ·{" "}
          <Link to="/v2/decision-desk" search={{ account: account.id }}>
            open its Decision Desk
          </Link>
        </caption>
        <thead>
          <tr>
            <th>Share</th>
            <th>You hold</th>
            <th>Price</th>
            <th>Suggestion</th>
            <th>Why</th>
          </tr>
        </thead>
        <tbody>
          {rows.map((r) => (
            <tr key={r.instrumentId}>
              <td>
                <Link to="/v2/stocks/$symbol" params={{ symbol: r.symbol }}>
                  {r.symbol}
                </Link>
              </td>
              <td>{formatInt(r.held)}</td>
              <td>
                {r.price === null ? "Not known" : formatPrice(r.price)}
                <br />
                <small className="dd-muted">
                  {r.dayChange === null
                    ? "not live"
                    : `${r.dayChange > 0 ? "+" : ""}${(r.dayChange * 100).toFixed(1)}% today`}
                </small>
              </td>
              <td className={TONE[r.action]}>{WHAT[r.action](r)}</td>
              <td>
                {r.reason}
                {r.headline && r.newsAt && (
                  <>
                    <br />
                    <small className="dd-muted">
                      {r.link ? (
                        <a href={r.link} target="_blank" rel="noreferrer">
                          {r.headline}
                        </a>
                      ) : (
                        r.headline
                      )}{" "}
                      · {r.source?.replaceAll("_", " ")} · {istDate(new Date(r.newsAt))}{" "}
                      {istHm(new Date(r.newsAt))} IST
                    </small>
                  </>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </>
  );
}
