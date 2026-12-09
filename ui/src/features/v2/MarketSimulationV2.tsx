import { SimulationFeedPanel } from "./SimulationFeedPanel";
import "./operations-center-v2.css";

export function MarketSimulationV2() {
  return (
    <main className="oc">
      <header className="oc-top">
        <div>
          <div className="oc-crumb">AURATRADE / RESEARCH ENVIRONMENT</div>
          <h1>Market Simulation</h1>
          <p className="oc-muted">Historical replay and synthetic market scenarios · Research only</p>
        </div>
      </header>
      <SimulationFeedPanel />
    </main>
  );
}
