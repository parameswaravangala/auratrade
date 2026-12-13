import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { z } from "zod";
import { getJson } from "@/api/client";
import { istWhen } from "./jobs-format";

const endpoint = "/api/v1/operations/intelligence/swing-shadow";
const snapshots = z.array(
  z.object({
    id: z.number(),
    recommendationId: z.number(),
    revision: z.number(),
    symbol: z.string(),
    strategy: z.string(),
    version: z.string(),
    evaluatedThrough: z.string(),
    result: z.object({
      state: z.string(),
      missingSession: z.string().nullable(),
      missingReason: z.string().nullable(),
      entryDate: z.string().nullable(),
      entryPrice: z.number().nullable(),
      exits: z.array(
        z.object({ date: z.string(), price: z.number(), fraction: z.number(), reason: z.string() }),
      ),
      openFraction: z.number(),
      markSession: z.string().nullable(),
      mark: z.number().nullable(),
      realizedGrossPerOriginalShare: z.number().nullable(),
      unrealizedGrossPerOriginalShare: z.number().nullable(),
    }),
  }),
);

const portfolioReport = z.object({
  eligibleSignals: z.number(),
  result: z.object({
    admitted: z.number(),
    rejected: z.number(),
    closed: z.number(),
    open: z.number(),
    ambiguous: z.number(),
    liquidityBlockedExits: z.number(),
    realizedNetPnl: z.number(),
    unrealizedGrossPnl: z.number().nullable(),
    costs: z.number(),
  }),
});

function price(value: number | null) {
  return value === null
    ? "—"
    : value.toLocaleString("en-IN", { style: "currency", currency: "INR", maximumFractionDigits: 2 });
}

export function SwingShadowReplayPanel({ session }: { session: string }) {
  const [open, setOpen] = useState(false);
  const [execution, setExecution] = useState({
    costBps: "0",
    slippageBps: "5",
    spreadBps: "0",
    participationPct: "1",
  });
  const client = useQueryClient();
  const queryKey = ["operations", "swing-shadow", session] as const;
  const stored = useQuery({
    queryKey,
    queryFn: ({ signal }) =>
      getJson(endpoint + "?session=" + encodeURIComponent(session), snapshots, { signal }),
    enabled: open,
    retry: false,
  });
  const replay = useMutation({
    mutationFn: () =>
      getJson(endpoint, snapshots, {
        method: "POST",
        contentType: "application/json",
        body: JSON.stringify({ session }),
      }),
    onSuccess: (data) => {
      client.setQueryData(queryKey, data);
    },
  });
  const cutoff = stored.data?.reduce(
    (latest, row) =>
      !latest || Date.parse(row.evaluatedThrough) > Date.parse(latest) ? row.evaluatedThrough : latest,
    "",
  );
  const params = new URLSearchParams({ session, evaluatedThrough: cutoff ?? "", ...execution }).toString();
  const portfolio = useQuery({
    queryKey: ["operations", "swing-shadow-portfolio", params],
    queryFn: ({ signal }) => getJson(endpoint + "/portfolio?" + params, portfolioReport, { signal }),
    enabled: open && !!cutoff && Object.values(execution).every((value) => value.trim() !== ""),
    retry: false,
  });
  return (
    <details
      onToggle={(event) => {
        setOpen(event.currentTarget.open);
      }}
    >
      <summary>Swing shadow replay</summary>
      <p>Published swing plans replayed on confirmed daily bars. P&amp;L is gross per original share.</p>
      <button
        className="oc-btn"
        type="button"
        disabled={replay.isPending}
        onClick={() => {
          replay.mutate();
        }}
      >
        {replay.isPending ? "Running swing replay…" : "Run swing replay"}
      </button>
      {replay.isError && <p role="alert">{replay.error.message}</p>}
      {stored.isError && <p role="alert">Stored swing replay is unavailable.</p>}
      {open && stored.isPending && !replay.isPending && <p className="oc-muted">Loading swing results…</p>}
      {stored.data?.length === 0 && (
        <p className="oc-muted">No swing replay has been recorded for this date.</p>
      )}
      {cutoff && (
        <details>
          <summary>Swing capital scenario</summary>
          <p>₹100,000 shared capital · 1% entry risk · 20% position cap · 5 slots</p>
          <fieldset>
            <legend>Execution assumptions</legend>
            {(
              [
                ["costBps", "Costs per side (bps)"],
                ["slippageBps", "Slippage per side (bps)"],
                ["spreadBps", "Full spread (bps)"],
                ["participationPct", "Daily volume limit (%)"],
              ] as const
            ).map(([key, label]) => (
              <label key={key}>
                {label}
                <input
                  type="number"
                  value={execution[key]}
                  onChange={(event) => {
                    const value = event.target.value;
                    setExecution((current) => ({ ...current, [key]: value }));
                  }}
                />
              </label>
            ))}
          </fieldset>
          {portfolio.isError && <p role="alert">Swing capital scenario is unavailable.</p>}
          {portfolio.data && (
            <dl className="oc-facts">
              <dt>Eligible / admitted / rejected</dt>
              <dd>
                {portfolio.data.eligibleSignals} / {portfolio.data.result.admitted} /{" "}
                {portfolio.data.result.rejected}
              </dd>
              <dt>Closed / open / unresolved</dt>
              <dd>
                {portfolio.data.result.closed} / {portfolio.data.result.open} /{" "}
                {portfolio.data.result.ambiguous + portfolio.data.result.liquidityBlockedExits}
              </dd>
              <dt>Realized net P&amp;L</dt>
              <dd>{price(portfolio.data.result.realizedNetPnl)}</dd>
              <dt>Unrealized gross P&amp;L</dt>
              <dd>{price(portfolio.data.result.unrealizedGrossPnl)}</dd>
              <dt>Modeled fees</dt>
              <dd>{price(portfolio.data.result.costs)}</dd>
            </dl>
          )}
        </details>
      )}
      {!!stored.data?.length && (
        <table className="oc-table" aria-label="Swing shadow outcomes">
          <thead>
            <tr>
              <th scope="col">Publication</th>
              <th scope="col">Status and entry</th>
              <th scope="col">Modeled exits</th>
              <th scope="col">Realized gross</th>
              <th scope="col">Open mark and unrealized gross</th>
            </tr>
          </thead>
          <tbody>
            {stored.data.map((row) => {
              const result = row.result;
              return (
                <tr key={row.id}>
                  <th scope="row">
                    {row.symbol}
                    <div>
                      {row.strategy} · {row.version}
                    </div>
                    <div>
                      Recommendation {row.recommendationId} · Revision {row.revision}
                    </div>
                  </th>
                  <td>
                    {result.state.replaceAll("_", " ")}
                    {result.entryDate && (
                      <div>
                        {result.entryDate} · {price(result.entryPrice)}
                      </div>
                    )}
                    {result.missingReason && (
                      <div>
                        {result.missingSession} · {result.missingReason.replaceAll("_", " ")}
                      </div>
                    )}
                    <div>Observed through {istWhen(row.evaluatedThrough)}</div>
                  </td>
                  <td>
                    {result.exits.length === 0
                      ? "—"
                      : result.exits.map((exit, index) => (
                          <div key={index}>
                            {exit.date} · {Math.round(exit.fraction * 100)}% at {price(exit.price)} ·{" "}
                            {exit.reason.replaceAll("_", " ")}
                          </div>
                        ))}
                  </td>
                  <td>{price(result.realizedGrossPerOriginalShare)}</td>
                  <td>
                    {result.markSession && (
                      <div>
                        {result.markSession} · {price(result.mark)}
                      </div>
                    )}
                    {price(result.unrealizedGrossPerOriginalShare)}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      )}
    </details>
  );
}
