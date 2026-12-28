import { useState } from "react";
import report from "./reversal250.json";

const pct = (v: number) => (v * 100).toFixed(2) + "%";
const definitions: Record<string, string> = {
  Primary: "Logistic model refitted every five sessions on the last 60 completed sessions.",
  Continuation: "Primary scores with a bonus for earlier gains and controlled substitutions.",
  Exhaustion: "Penalises an unsupported surge.",
  Adaptive: "Incorporates historical factor differences from completed sessions.",
  Rebound: "Ranks prior declines by depth, recovery from the low and unusual volume.",
  Blend: "Offers up to two places from Continuation to the strongest new rebound candidates.",
  Protected:
    "Replaces up to two unsupported surges only when the challenger recovered at least 40% of its prior range on 1.5× or higher volume.",
  Competition:
    "Uses Continuation unless a challenger beats both Primary and Continuation on hits and mean net change over the preceding 60 days.",
  "Prior return": "Largest volatility-adjusted prior move.",
  "Prior volume": "Largest relative volume surge.",
  "Simple reversal": "Lowest volatility-adjusted five-day return.",
};
export function Validation({ back }: { back: () => void }) {
  const [selected, select] = useState("Primary");
  const [cost, change] = useState(20);
  const best = Math.max(...report.rows.map((r) => r.hits));
  const study = report.rows.find((r) => r.name === selected);
  const labels = report.rows
    .filter((r) => r.hits === best)
    .map((r) => r.name)
    .join(", ");
  return (
    <section className="omega-learning pi" aria-label="250-session research">
      <header>
        <b>250-session validation</b> · {report.start} to {report.end}
      </header>
      <div className="pi-controls">
        <button className="validation-link" type="button" onClick={back}>
          Back to 60-session tests
        </button>
        <label>
          Round-trip cost
          <select
            value={cost}
            onChange={(e) => {
              change(Number(e.target.value));
            }}
          >
            {[0, 10, 20, 30, 50].map((c) => (
              <option key={c} value={c}>
                {c} basis points
              </option>
            ))}
          </select>
        </label>
      </div>
      <p>
        <strong>
          {labels} led with {best} hits.
        </strong>{" "}
        Protected made {report.swaps} swaps, adding {report.added} leaders and removing {report.lost}.
        Research only.
      </p>
      {study && (
        <details>
          <summary>
            {study.name} · mean opening gap {pct(study.gap)} · open to close {pct(study.intraday)}
          </summary>
          <p>
            Across {study.priced} priced picks, previous close to close averaged {pct(study.close)}. From open
            to close, winners averaged {pct(study.hitMove)} and all other picks averaged {pct(study.missMove)}
            . These averages include all quoted picks before trading costs or liquidity checks.
          </p>
        </details>
      )}
      <div className="omega-scroll" style={{ overflowX: "auto" }}>
        <table className="validation-table">
          <thead>
            <tr>
              <th>Model</th>
              <th>Hits</th>
              <th>Days hit</th>
              <th>Mean net</th>
              <th>First / last 125</th>
            </tr>
          </thead>
          <tbody>
            {report.rows.map((r) => (
              <tr key={r.name}>
                <th scope="row">
                  <button
                    type="button"
                    aria-pressed={selected === r.name}
                    onClick={() => {
                      select(r.name);
                    }}
                  >
                    {r.name}
                  </button>
                </th>
                <td>
                  {r.hits}/{r.picks}
                </td>
                <td>{r.days}</td>
                <td>{pct(r.gross - (cost / 10000) * (1 - r.cash / (report.sessions * 10)))}</td>
                <td>
                  {r.first} / {r.second}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {study && (
        <div aria-live="polite">
          <p>
            <strong>{study.name}</strong> · {definitions[study.name]}
          </p>
          <p>
            Days with hits {study.days} · First / last 125 sessions {study.first} / {study.second}. Daily hit
            counts vs Continuation · {study.wins} wins · {study.losses} losses ·{" "}
            {report.sessions - study.wins - study.losses} ties. Estimated 95% interval for additional hits per
            day · {study.paired.map((n) => n.toFixed(3)).join(" to ")}.
          </p>
          <details>
            <summary>
              Evidence check · {study.passes ? "both controls cleared" : "insufficient evidence"}
            </summary>
            <p>
              To clear the check, the lower endpoints for additional daily hits and net change must both be
              positive against both benchmarks at 20 basis points. No automatic promotion.
            </p>
            {Object.entries(study.checks).map(([k, x]) => (
              <p key={k}>
                {k} · hits {x.hit.map((v) => v.toFixed(3)).join(" to ")} · net {x.net.map(pct).join(" to ")}
              </p>
            ))}
            <p>
              Rolling hit rate · {pct(study.expected)} estimated vs {pct(study.observed)} observed over the
              final 190 days. Each estimate uses the previous 60 lists. This is a model average, not a
              probability for one stock.
            </p>
          </details>
          <details>
            <summary>Drawdown, market breadth and cash</summary>
            <p>
              Maximum drawdown at 20 basis points · {pct(study.drawdown)}. {study.cash} of 2,500 positions
              left in cash.
            </p>
            <p>
              Hits by prior market breadth · weak {study.regimes.Weak} in {report.regimes.Weak} days · mixed{" "}
              {study.regimes.Mixed} in {report.regimes.Mixed} days · strong {study.regimes.Strong} in{" "}
              {report.regimes.Strong} days.
            </p>
          </details>
        </div>
      )}
      <details>
        <summary>Rebound evidence and selection rules</summary>
        {Object.entries(report.calibration).map(([k, v]) => (
          <p key={k}>
            {k} · {v[1]} leaders in {v[0]} rebound picks
          </p>
        ))}
        <p>
          Supported means elevated volume and recovery. These observed rates are not individual stock
          probabilities. Competition selected a challenger on {report.challengerDays} days. No changes to live
          rankings.
        </p>
      </details>
      <details>
        <summary>What the test measures</summary>
        <p>
          A hit is a pick in the eligible closing top ten. Model inputs stop at the prior close. Each day has
          ten equal slots. Missing or untradeable positions stay in cash. Net change assumes execution at the
          open and close and deducts the selected cost. The liquidity simulation requires ₹10,000 to fit
          within 1% of daily traded value estimated at the open. Actual fills may differ.
        </p>
        <p>
          The 95% interval uses 2,000 paired resamples of ten-day blocks. Minimum close coverage{" "}
          {pct(report.coverage)}. Adjusted historical bars can introduce survivorship and revision bias. No
          historical order book, news, sector or delivery evidence was assumed. This window is separate from
          the two shorter tests.
        </p>
      </details>
    </section>
  );
}
