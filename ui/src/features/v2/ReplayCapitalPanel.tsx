import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { z } from "zod";
import { getJson } from "@/api/client";
import { istWhen } from "./jobs-format";
import { simulationEndpoint } from "./simulation-schema";

const schema = z.object({
  session: z.string(),
  marketTime: z.string(),
  eligibleSignals: z.number().optional(),
  result: z.object({
    admitted: z.number(),
    rejected: z.number(),
    closed: z.number(),
    open: z.number(),
    ambiguous: z.number(),
    liquidityBlockedExits: z.number().optional(),
    cash: z.number(),
    reservedEntryValue: z.number(),
    realizedNetPnl: z.number(),
    costs: z.number(),
    bookEquity: z.number().nullable(),
    bookDrawdownPct: z.number().nullable(),
    marketValue: z.number().nullable(),
    unrealizedGrossPnl: z.number().nullable(),
    marketEquity: z.number().nullable(),
    marketDrawdownPct: z.number().nullable(),
    equityCurve: z.array(z.object({ at: z.string(), equity: z.number().nullable() })),
  }),
});

const money = (value: number | null) =>
  value === null
    ? "Unavailable"
    : value.toLocaleString("en-IN", { style: "currency", currency: "INR", maximumFractionDigits: 2 });

function EquityCurve({ points }: { points: z.infer<typeof schema>["result"]["equityCurve"] }) {
  const valid = points.flatMap((point) => (point.equity === null ? [] : [point.equity]));
  if (valid.length < 2) return <p>Not enough verified minute-close valuations to plot equity.</p>;
  const low = Math.min(...valid);
  const high = Math.max(...valid);
  const spread = high - low || 1;
  const path = points
    .map((point, index) => {
      if (point.equity === null) return "";
      const x = 10 + (index / Math.max(1, points.length - 1)) * 580;
      const y = 110 - ((point.equity - low) / spread) * 100;
      const command = index === 0 || points[index - 1]?.equity === null ? "M" : "L";
      return command + x.toFixed(2) + " " + y.toFixed(2);
    })
    .join(" ");
  return (
    <figure>
      <figcaption>
        Minute-close equity · {money(low)} – {money(high)}
      </figcaption>
      <svg viewBox="0 0 600 120" role="img" aria-label="Historical minute-close equity curve">
        <path d={path} fill="none" stroke="currentColor" strokeWidth="2" />
      </svg>
    </figure>
  );
}

export function ReplayCapitalPanel({
  session,
  execution,
}: {
  session: string;
  execution: Record<string, string>;
}) {
  const [capital, setCapital] = useState("100000");
  const [risk, setRisk] = useState("1");
  const [cap, setCap] = useState("20");
  const [slots, setSlots] = useState("5");

  const params = new URLSearchParams({
    capital,
    riskPct: risk,
    positionPct: cap,
    maxPositions: slots,
    ...execution,
  }).toString();
  const query = useQuery({
    queryKey: ["operations", "simulation-capital", session, params],
    queryFn: ({ signal }) => getJson(simulationEndpoint + "/capital?" + params, schema, { signal }),
    refetchInterval: 5000,
    retry: false,
    enabled: [capital, risk, cap, slots, ...Object.values(execution)].every((v) => v.trim() !== ""),
  });
  const result = query.data?.result;
  return (
    <section className="oc-panel" aria-label="Replay capital model">
      <header className="oc-panel-head">
        <h2>Portfolio capital model</h2>
        <span className="oc-meta">WHAT-IF · NOT PAPER ORDERS</span>
      </header>
      <div className="oc-panel-body">
        <p>
          Shared capital across strategies. Prices include adverse slippage and half the assumed spread per
          side. Sizes are limited by the observed bar volume.
        </p>
        {[
          ["Initial capital (₹)", capital, setCapital],
          ["Risk per entry (%)", risk, setRisk],
          ["Position cap (%)", cap, setCap],
          ["Maximum open positions", slots, setSlots],
        ].map(([label, value, set]) => (
          <label key={String(label)}>
            {String(label)}
            <input
              type="number"
              value={String(value)}
              onChange={(event) => {
                if (typeof set === "function") set(event.target.value);
              }}
            />
          </label>
        ))}
        {query.isError && <p role="alert">Capital model unavailable. Check assumptions.</p>}
        {result && query.data && (
          <>
            <p>As of {istWhen(query.data.marketTime)}</p>
            <dl className="oc-facts">
              <dt>Available cash</dt>
              <dd>{money(result.cash)}</dd>
              <dt>Reserved entry value</dt>
              <dd>{money(result.reservedEntryValue)}</dd>
              <dt>Closed net P&amp;L (assumed costs)</dt>
              <dd>{money(result.realizedNetPnl)}</dd>
              <dt>Total modeled costs</dt>
              <dd>{money(result.costs)}</dd>
              <dt>Market value of open positions</dt>
              <dd>{money(result.marketValue)}</dd>
              <dt>Unrealized gross P&amp;L</dt>
              <dd>{money(result.unrealizedGrossPnl)}</dd>
              <dt>Marked portfolio equity</dt>
              <dd>{money(result.marketEquity)}</dd>
              <dt>Minute-close maximum drawdown</dt>
              <dd>
                {result.marketDrawdownPct === null
                  ? "Unavailable"
                  : result.marketDrawdownPct.toFixed(2) + "%"}
              </dd>
              <dt>Book equity (not marked to market)</dt>
              <dd>{money(result.bookEquity)}</dd>
              <dt>Book-equity drawdown</dt>
              <dd>
                {result.bookDrawdownPct === null ? "Unavailable" : result.bookDrawdownPct.toFixed(2) + "%"}
              </dd>
              {query.data.eligibleSignals !== undefined && (
                <>
                  <dt>Eligible replay signals</dt>
                  <dd>{query.data.eligibleSignals}</dd>
                </>
              )}
              <dt>Admitted / rejected entries</dt>
              <dd>
                {result.admitted} / {result.rejected}
              </dd>
              {result.liquidityBlockedExits !== undefined && result.liquidityBlockedExits > 0 && (
                <>
                  <dt>Exits blocked by modeled liquidity</dt>
                  <dd>{result.liquidityBlockedExits}</dd>
                </>
              )}
              <dt>Closed / open / ambiguous</dt>
              <dd>
                {result.closed} / {result.open} / {result.ambiguous}
              </dd>
            </dl>
            <EquityCurve points={result.equityCurve} />
            <p>
              Missing or ambiguous valuations leave gaps in the curve. Drawdown is unavailable if any required
              minute is missing. Book equity uses entry cost basis.
            </p>
          </>
        )}
      </div>
    </section>
  );
}
