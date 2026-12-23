import { useState } from "react";
import { Link } from "@tanstack/react-router";
import { useOmegaLinkStatus, useOmegaRecommendations, useOmegaTrace } from "@/api/queries";
import type { OmegaRecommendation } from "@/api/schemas";

const STATE: Record<string, string> = {
  RESEARCH_ONLY: "Research only",
  ABSTAINED: "Abstained",
  BLOCKED: "Refused by account rules",
  PROPOSED: "Waiting for a decision",
  OPEN: "Held",
  EXITING: "Exit proposed",
  CLOSED: "Closed",
  INVALIDATED: "Invalidated",
  EXPIRED: "Expired",
  DECLINED: "Declined",
};

function ist(at: string | null): string {
  return at === null
    ? "never"
    : new Date(at).toLocaleString("en-IN", {
        timeZone: "Asia/Kolkata",
        dateStyle: "medium",
        timeStyle: "short",
      });
}

/**
 * What the Omega process sent over the signed link and what AuraTrade did with it, from the stored
 * messages. Nothing here can place or approve an order.
 */
export function OmegaLinkPanel() {
  const status = useOmegaLinkStatus();
  const on = status.data?.enabled === true;
  const rows = useOmegaRecommendations(on);
  const [open, setOpen] = useState<string | null>(null);
  const s = status.data;

  return (
    <section className="or-panel or-compare" aria-label="Omega recommendations">
      <header>
        <b>Omega recommendations</b>
        {s?.reconciliation && (
          <span className="or-panel-note">
            {s.reconciliation.status === "MATCHED"
              ? "both sides agree"
              : s.reconciliation.status === "IN_FLIGHT"
                ? "messages in flight"
                : `sides disagree: ${s.reconciliation.issues}`}{" "}
            · {ist(s.reconciliation.checkedAt)}
          </span>
        )}
      </header>
      {status.isPending && <p className="or-panel-note">Loading the link status…</p>}
      {status.isError && (
        <p className="or-panel-note">Omega link status unavailable: {status.error.message}</p>
      )}
      {s && !s.enabled && (
        <p className="or-panel-note">The Omega link is off, so there are no recommendations to show.</p>
      )}
      {s && on && (
        <>
          <p className="or-compare-summary">
            Last message from Omega {ist(s.lastReceivedAt)}. {s.sent.pending} waiting to be acknowledged,{" "}
            {s.received.dead + s.sent.dead} dead letters.
          </p>
          {s.fixtureAccountId !== null && (
            <p className="or-compare-summary" role="note">
              <b>Test fixture:</b> paper account {s.fixtureAccountId} may act on unqualified, synthetic
              recommendations. Its results say nothing about returns.
            </p>
          )}
          {rows.isError && <p className="or-panel-note">Recommendations unavailable: {rows.error.message}</p>}
          {rows.data && (
            <table aria-label="Omega messages">
              <thead>
                <tr>
                  <th>When (IST)</th>
                  <th>Share</th>
                  <th>Status</th>
                  <th>Omega's reason</th>
                  <th>What AuraTrade did</th>
                  <th>Evidence</th>
                </tr>
              </thead>
              <tbody>
                {rows.data.map((r) => (
                  <Row
                    key={r.recommendationId}
                    row={r}
                    open={open === r.recommendationId}
                    onToggle={() => {
                      setOpen(open === r.recommendationId ? null : r.recommendationId);
                    }}
                  />
                ))}
                {rows.data.length === 0 && (
                  <tr>
                    <td colSpan={6}>Omega has sent no recommendation yet.</td>
                  </tr>
                )}
              </tbody>
            </table>
          )}
          <small className="or-panel-note">{s.limits.join(" ")}</small>
        </>
      )}
    </section>
  );
}

function Row({ row, open, onToggle }: { row: OmegaRecommendation; open: boolean; onToggle: () => void }) {
  const trace = useOmegaTrace(open ? row.recommendationId : null);
  return (
    <>
      <tr>
        <td>{ist(row.createdAt)}</td>
        <td>
          {row.symbol === "NONE" ? (
            "—"
          ) : (
            <Link to="/v2/stocks/$symbol" params={{ symbol: row.symbol }}>
              {row.symbol}
            </Link>
          )}
        </td>
        <td>
          {STATE[row.state] ?? row.state}
          {row.eligibility === "PAPER_FIXTURE" && " (test fixture)"}
        </td>
        <td>{row.omegaReason ?? "—"}</td>
        <td>{row.type === "ABSTENTION" ? "Nothing to do" : (row.reason ?? "—")}</td>
        <td>
          <button type="button" aria-expanded={open} onClick={onToggle}>
            {open ? "Hide messages" : "Messages"}
          </button>
        </td>
      </tr>
      {open && (
        <tr>
          <td colSpan={6}>
            {trace.isPending && "Loading messages…"}
            {trace.isError && `Messages unavailable: ${trace.error.message}`}
            {trace.data && (
              <ol aria-label={`Messages about ${row.symbol}`}>
                {trace.data.map((m) => (
                  <li key={m.direction + m.seq.toString()}>
                    {ist(m.createdAt)} · {m.direction === "omega->auratrade" ? "from Omega" : "to Omega"} ·{" "}
                    {m.type} · {m.status.toLowerCase()}
                    {m.reason ? ` (${m.reason})` : ""} · <code>{m.id.slice(0, 12)}</code>
                  </li>
                ))}
              </ol>
            )}
          </td>
        </tr>
      )}
    </>
  );
}
