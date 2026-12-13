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
  unknownLineage: z.number().optional(),
  signalsWithCoverageGaps: z.number().optional(),
  winRatePct: z.number().nullable(),
  averageGrossReturnPct: z.number().nullable(),
  averageRealizedR: z.number().nullable(),
  netModeled: z.number().optional(),
  averageNetReturnPct: z.number().nullish(),
});

const performanceSchema = z.object({
  session: z.string(),
  marketTime: z.string(),
  strategies: z.array(metricSchema),
});

function display(value: number | null, suffix: string) {
  return value === null ? "Unavailable" : value.toFixed(2) + suffix;
}

export function ReplayPerformancePanel({
  session,
  execution,
}: {
  session: string;
  execution: Record<string, string>;
}) {
  const params = new URLSearchParams(execution).toString();
  const performance = useQuery({
    queryKey: ["operations", "simulation-performance", session, params],
    queryFn: ({ signal }) =>
      getJson(simulationEndpoint + "/performance?" + params, performanceSchema, { signal }),
    enabled: Object.values(execution).every((value) => value.trim() !== ""),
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
          Each net result models one share under the shared execution assumptions. Gross returns use the
          observed bar prices. Win rate uses resolved gross outcomes.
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
                  {row.unknownLineage !== undefined && row.unknownLineage > 0 && (
                    <>
                      <dt>Unknown recommendation revision</dt>
                      <dd>{row.unknownLineage}</dd>
                    </>
                  )}
                  {row.signalsWithCoverageGaps !== undefined && row.signalsWithCoverageGaps > 0 && (
                    <>
                      <dt>Signals with missing data or zero volume</dt>
                      <dd>{row.signalsWithCoverageGaps}</dd>
                    </>
                  )}
                  <dt>Wins / losses / breakeven</dt>
                  <dd>
                    {row.wins} / {row.losses} / {row.breakeven}
                  </dd>
                  <dt>Win rate (resolved only)</dt>
                  <dd>{display(row.winRatePct, "%")}</dd>
                  <dt>Average gross return per resolved outcome</dt>
                  <dd>{display(row.averageGrossReturnPct, "%")}</dd>
                  <dt>Average net return per modeled outcome</dt>
                  <dd>{display(row.averageNetReturnPct ?? null, "%")}</dd>
                  {row.netModeled !== undefined && (
                    <>
                      <dt>Outcomes eligible under execution assumptions</dt>
                      <dd>{row.netModeled}</dd>
                    </>
                  )}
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
