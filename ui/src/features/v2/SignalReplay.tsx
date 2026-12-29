import { useState } from "react";
import report from "./phase4.json";
const names = ["Primary", "Continuation", "Exhaustion", "Adaptive"] as const;
const labels = [
  "Pre-open filings · 250 days",
  "Filings to 10:15 · 250 days",
  "Pre-open filings · 60 days",
  "Filings to 10:15 · 60 days",
  "5-minute volume · 57 days",
  "Saved filings · 28 Dec",
  "Volume · rankable stocks",
  "Volume · all stocks",
];
export function SignalReplay({ back }: { back: () => void }) {
  const [index, choose] = useState(7);
  const r = report.rows[index];
  if (!r) return null;
  return (
    <section className="omega-learning pi" aria-label="Signal replay">
      <header>
        <b>Phase 4 · early signals</b> · {r.start}
        {r.days > 1 ? " to " + r.end : ""} · IST
      </header>
      <div className="pi-controls">
        <button type="button" className="validation-link" onClick={back}>
          Back to studies
        </button>
        <label>
          Signal study
          <select
            value={index}
            onChange={(e) => {
              choose(Number(e.target.value));
            }}
          >
            {labels.map((t, i) => (
              <option key={t} value={i}>
                {t}
              </option>
            ))}
          </select>
        </label>
      </div>
      <p>
        <strong>
          {r.hits} closing leaders from {r.alerts.toLocaleString("en-IN")} alerts
        </strong>{" "}
        · {((100 * r.hits) / r.alerts).toFixed(2)}% precision · {r.extra} absent from all four rankings.
      </p>
      <p>
        First ten per day · {r.firstTen} hits in {r.limitedAlerts} alerts. Coverage included {r.reachable} of{" "}
        {10 * r.days} leaders.
      </p>
      {index >= 6 && (
        <details open>
          <summary>First detections · simulated</summary>
          {report.leaders
            .filter((x) => index === 7 || x.eligible)
            .map((x) => (
              <p key={x.symbol}>
                <b>{x.symbol}</b> · {x.time} · +{x.gain.toFixed(2)}% already gained ·{" "}
                {(100 * x.after).toFixed(2)}% to close{!x.eligible ? " · short history" : ""}
              </p>
            ))}
        </details>
      )}
      <details>
        <summary>Compare with the four morning rankings</summary>
        {names.map((name) => (
          <p key={name}>
            <b>{name}</b> · {r[name]} hits from {r.days * 10} picks overall · {r[`${name}Covered` as const]}{" "}
            from {r[`${name}Slots` as const]} within signal coverage.
          </p>
        ))}
        <p>
          These are the original lists on matching days. Intraday observations have later information. Filing
          alerts may use fewer than ten slots.
        </p>
      </details>
      <details>
        <summary>Timing and limitations</summary>
        <p>
          {index < 4
            ? "NSE dissemination times stand in for feed receipt. First observed category in 30 days. The later window includes pre-open filings."
            : index === 4
              ? "Five-minute sensitivity test on a smaller stock universe. Uses completed bars, last traded closes and the same turnover threshold. This cannot validate one-minute timing."
              : index === 5
                ? "NSE and BSE archive with recorded receipt times. Restricted to rankable names."
                : "60 archived scans from 09:15 to 10:15. Snapshot publication approximates receipt. These were retrospective detections, not live forecasts."}
        </p>
        <p>
          Earlier observations come first. Simultaneous volume alerts use the larger acceleration multiple,
          then alphabetical order. Returns exclude costs and execution delay.
        </p>
        {r.remaining !== null && (
          <p>
            Mean change to close · {(r.remaining * 100).toFixed(3)}% across {r.priced} priced alerts.
          </p>
        )}
      </details>
      <p>Auction unscored · no archived depth snapshots.</p>
    </section>
  );
}
