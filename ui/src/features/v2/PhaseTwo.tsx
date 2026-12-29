import deals from "./deals.json";
import { useState } from "react";
import data from "./phase2.json";

const pct = (value: number) => (100 * value).toFixed(3) + "%";
const signed = (n: number) => (n > 0 ? "+" + String(n) : String(n));
const notes: Record<string, string> = {
  Orders: "Slot 9 favours an overnight contract win with the largest prior volume surge.",
  Positions:
    "Slot 10 favours momentum when FII and DII index futures are net long and low volatility when net short. Candidates come from the four lists.",
  Combined: "Uses both rules on Continuation. The first eight stocks stay in place.",
  Auction: "Adds a 09:12 IST update to slot 8 using sustained buy imbalance.",
};
export function PhaseTwo({ back }: { back: () => void }) {
  const [lag, setLag] = useState(1);
  const [model, setModel] = useState("Combined");
  const selected = data.rows.find((r) => r.name === model);
  const book = data.rows.find((r) => r.name === "Auction");
  return (
    <section className="omega-learning pi" aria-label="Phase 2 research">
      <header>
        <b>Phase 2 · 250 sessions</b> · {data.start} to {data.end}
      </header>
      <div className="pi-controls">
        <button type="button" className="validation-link" onClick={back}>
          Back to 60-session tests
        </button>
        <label>
          Compare
          <select
            value={model}
            onChange={(e) => {
              setModel(e.target.value);
            }}
          >
            {data.rows.slice(4).map((r) => (
              <option key={r.name}>{r.name}</option>
            ))}
          </select>
        </label>
      </div>
      <p>
        <strong>
          {model} · {selected?.days}/250 sessions
        </strong>{" "}
        {notes[model]}
      </p>
      <details>
        <summary>Stock-specific deals · all four rankings</summary>
        <div className="pi-controls">
          <label>
            Deal timing
            <select
              value={lag}
              onChange={(e) => {
                setLag(Number(e.target.value));
              }}
            >
              <option value={1}>Prior session</option>
              <option value={2}>Two sessions earlier</option>
            </select>
          </label>
        </div>
        <p>
          Separate test · slot 10 takes the largest positive net purchase among eligible names outside the
          first nine. {deals.matched} of {deals.trades} NSE bulk and block records matched fund, ETF, pension
          or insurance names. Client names are a proxy. Publication times were unavailable.
        </p>
        {deals.rows
          .filter((r) => r.lag === lag)
          .map((r) => (
            <details key={r.model}>
              <summary>
                {r.model} · {r.before} → {r.after} hits
              </summary>
              <p>
                {r.days} sessions · {r.changes} swaps · {r.added} gained, {r.lost} lost. Mean net{" "}
                {pct(r.original)} → {pct(r.net)}. 95% interval for extra daily hits {r.interval.join(" to ")}.
              </p>
            </details>
          ))}
        <p>All intervals include zero. No ranking change is supported.</p>
      </details>
      {selected?.paired ? (
        <>
          <p>
            {selected.hits} hits from {selected.days * 10} picks · mean net {pct(selected.net)} ·{" "}
            {selected.changed} days changed vs Continuation
          </p>
          <div className="omega-scroll">
            <table className="validation-table">
              <thead>
                <tr>
                  <th>Ranking</th>
                  <th>Hits</th>
                  <th>Mean net</th>
                  <th>Hit Δ</th>
                </tr>
              </thead>
              <tbody>
                {selected.paired.map((r) => (
                  <tr key={r.name}>
                    <th scope="row">{r.name}</th>
                    <td>{selected.hits - r.hits}</td>
                    <td>{pct(selected.net - r.net)}</td>
                    <td>{signed(r.hits)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <p>Positive Δ means {model} found more closing leaders on the same days.</p>
          <details>
            <summary>Return differences and uncertainty</summary>
            {selected.paired.map((r) => (
              <p key={r.name}>
                vs {r.name} · net difference {(100 * r.net).toFixed(3)} percentage points ·{" "}
                {r.interval.length
                  ? "95% interval for extra hits per day " + r.interval.join(" to ")
                  : "interval unavailable"}
              </p>
            ))}
            <p>
              Paired 10-session blocks, 2,000 resamples. Intervals spanning zero leave the direction
              uncertain.
            </p>
          </details>
        </>
      ) : null}
      {!book?.days && (
        <p>
          <strong>Auction unscored · 0/250</strong> Missing timestamped depth. Opening prices were excluded
          from signals.
        </p>
      )}
      <details>
        <summary>Inputs and assumptions</summary>
        <p>
          {data.events} eligible stock-days with NSE contract wins disseminated after the prior close and
          before 09:00 IST. Prior-session FII and DII index futures were net long on {data.positive} days.
          These market totals can include hedges. File availability by forecast time is assumed.
        </p>
        <p>
          Hits count top-ten closing gainers. Mean daily open-to-close return assumes 20 basis points round
          trip and holds unfilled slots in cash. Reconstructed membership and adjusted prices can bias
          results. Research only.
        </p>
        <p>
          Auction requires two readings at least 15 seconds apart for 80% of stocks during 09:05–09:08 IST.
        </p>
      </details>
    </section>
  );
}
