import { useQuery } from "@tanstack/react-query";
import { z } from "zod";
import { getJson } from "@/api/client";
import { istWhen } from "./jobs-format";
import { simulationEndpoint } from "./simulation-schema";

const metricSchema = z.object({
  strategy: z.string(),
  version: z.string(),
  published: z.number(),
  entered: z.number(),
  resolved: z.number(),
  wins: z.number(),
  losses: z.number(),
  breakeven: z.number(),
  ambiguous: z.number(),
  awaitingExit: z.number(),
  notEntered: z.number(),
  winRatePct: z.number().nullable(),
  averageGrossReturnPct: z.number().nullable(),
  averageRealizedR: z.number().nullable(),
});

const performanceSchema = z.object({
  session: z.string(),
  marketTime: z.string(),
  strategies: z.array(metricSchema),
});

function display(value: number | null, suffix: string) {
  return value === null ? "Unavailable" : value.toFixed(2) + suffix;
}

export function ReplayPerformancePanel({ session }: { session: string }) {
  const performance = useQuery({
    queryKey: ["operations", "simulation-performance", session],
    queryFn: ({ signal }) => getJson(simulationEndpoint + "/performance", performanceSchema, { signal }),
    refetchInterval: 1000,
    retry: false,
  });
  return (
    <section className="oc-panel" aria-label="Historical strategy performance">
      <header className="oc-panel-head">
        <h2>Strategy performance</h2>
        <span className="oc-meta">HISTORICAL · GROSS RESEARCH OUTCOMES</span>
      </header>
      <div className="oc-panel-body">
        <p>
          Independent modeled entries and exits, not portfolio returns. Costs and slippage are excluded.
          Win rate uses resolved outcomes only; ambiguous and unresolved results are reported separately.
        </p>
        {performance.isPending && <p role="status">Loading research outcomes…</p>}
        {performance.isError && <p role="alert">Performance refresh failed.</p>}
        {performance.data && (
          <>
            <p>As of {istWhen(performance.data.marketTime)}</p>
            {performance.data.strategies.length === 0 && <p>No recommendations published in this session.</p>}
            {performance.data.strategies.map((row) => (
              <article key={row.strategy + row.version} className="oc-alert">
                <h3>
                  {row.strategy} · {row.version}
                </h3>
                <dl className="oc-facts">
                  <dt>Recommendations / modeled entries</dt>
                  <dd>
                    {row.published} / {row.entered}
                  </dd>
                  <dt>Resolved / ambiguous / awaiting exit</dt>
                  <dd>
                    {row.resolved} / {row.ambiguous} / {row.awaitingExit}
                  </dd>
                  <dt>Not entered</dt>
                  <dd>{row.notEntered}</dd>
                  <dt>Wins / losses / breakeven</dt>
                  <dd>
                    {row.wins} / {row.losses} / {row.breakeven}
                  </dd>
                  <dt>Win rate (resolved only)</dt>
                  <dd>{display(row.winRatePct, "%")}</dd>
                  <dt>Average gross return per resolved outcome</dt>
                  <dd>{display(row.averageGrossReturnPct, "%")}</dd>
                  <dt>Average realized reward / initial risk</dt>
                  <dd>{display(row.averageRealizedR, " R")}</dd>
                </dl>
              </article>
            ))}
          </>
        )}
      </div>
    </section>
  );
}
