import { useQuery } from "@tanstack/react-query";
import { ApiError, getJson } from "@/api/client";
import { simulationEndpoint, simulationStatusSchema } from "./SimulationFeedPanel";
import { istWhen } from "./jobs-format";
import "./operations-center-v2.css";

export function SimulationResearchPanel({ mode }: { mode: "plans" | "alerts" }) {
  const status = useQuery({
    queryKey: ["operations", "simulation"],
    queryFn: ({ signal }) => getJson(simulationEndpoint, simulationStatusSchema, { signal }),
    retry: false,
    refetchInterval: (query) => (query.state.status === "error" ? false : 1000),
  });
  if (status.error instanceof ApiError && [403, 404].includes(status.error.status)) return null;
  if (!status.data) return null;
  const { researchPlans, alerts } = status.data;
  return (
    <section className="oc-panel" aria-label="Simulation research evidence">
      <header className="oc-panel-head">
        <h2>{mode === "plans" ? "Simulation research plans" : "Simulation lifecycle alerts"}</h2>
        <span className="oc-meta">SIMULATED · RESEARCH ONLY</span>
      </header>
      <div className="oc-panel-body">
        {status.isError && <p role="alert">Simulation data refresh failed; showing last available data.</p>}
        <p>Experimental evidence from the current simulation, not live market recommendations.</p>
        {mode === "alerts" ? (
          <ul className="oc-list">
            {alerts.length === 0 && <li>No simulation alerts recorded.</li>}
            {[...alerts].reverse().map((alert) => (
              <li key={alert.id} className="oc-alert">
                <strong>{alert.eventType}</strong>
                <p>Opportunity #{alert.opportunityId}</p>
                <span className="oc-muted">{istWhen(alert.marketAt)} · simulated market time</span>
              </li>
            ))}
          </ul>
        ) : (
          <ul className="oc-list">
            {researchPlans.length === 0 && <li>No research plan has passed qualification.</li>}
            {researchPlans.map((plan) => (
              <li key={plan.signalType + plan.observedAt} className="oc-alert">
                <strong>{plan.signalType.replaceAll("_", " ")}</strong>
                <p>
                  Entry ₹{plan.entry.toFixed(2)} · Max ₹{plan.maxEntry.toFixed(2)}
                </p>
                <p>
                  Stop ₹{plan.stop.toFixed(2)} · Target ₹{plan.target.toFixed(2)}
                </p>
                <p>
                  Entry deadline {istWhen(plan.validUntil)} · Rule score {plan.ruleScore}/100
                </p>
                <small>Historical plan evidence. Check simulation alerts for lifecycle changes.</small>
              </li>
            ))}
          </ul>
        )}
      </div>
    </section>
  );
}
