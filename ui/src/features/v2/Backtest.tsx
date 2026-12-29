import { RankStudy } from "./SignalRank";
import { SignalReplay } from "./SignalReplay";
import { PhaseTwo } from "./PhaseTwo";
import { Validation } from "./Validation";
import { useState } from "react";
import archive from "./replayArchive.json";
import recent from "./replay60.json";
const names = [
  "Continuation",
  "Hybrid",
  "Unfiltered",
  "Ensemble",
  "Primary",
  "Exhaustion",
  "Adaptive",
  "Fixed weights",
] as const;
type Model = (typeof names)[number];
const pct = (n: number) => (100 * n).toFixed(2) + "%";
const avg = (v: number[]) => (v.length ? pct(v.reduce((a, b) => a + b, 0) / v.length) : "—");
export function Backtest() {
  const [date, setDate] = useState("");
  const [proxy, setProxy] = useState(false);
  const [skip, setSkip] = useState(false);
  const [older, setOlder] = useState(false);
  const [expanded, expand] = useState(false);
  const [phase, showPhase] = useState(false);
  const [signals, showSignals] = useState(false);
  const [ranking, showRanking] = useState(false);
  if (ranking)
    return (
      <RankStudy
        back={() => {
          showRanking(false);
        }}
      />
    );
  if (signals)
    return (
      <SignalReplay
        back={() => {
          showSignals(false);
        }}
      />
    );
  if (phase)
    return (
      <PhaseTwo
        back={() => {
          showPhase(false);
        }}
      />
    );
  if (expanded)
    return (
      <Validation
        back={() => {
          expand(false);
        }}
      />
    );
  const data = older ? archive : recent;
  const days = data.filter((d) => (!date || d.day === date) && (!skip || !d.rebuilt));
  const key = proxy ? "sectorProxy" : "models";
  const full = days.filter((d) => names.every((m) => Number.isFinite(d[key][m].ret)));
  const count = (model: Model) => days.reduce((sum, d) => sum + d[key][model].hits, 0);
  const impact = count("Hybrid") - count("Unfiltered");
  function stats(model: Model) {
    const hits = days.map((d) => d[key][model].hits);
    const wins = days.filter((d) => d[key].Hybrid.hits > d[key][model].hits).length;
    const losses = days.filter((d) => d[key].Hybrid.hits < d[key][model].hits).length;
    return (
      <tr key={model}>
        <th scope="row">{model}</th>
        <td>
          {hits.reduce((a, b) => a + b, 0)}/{days.length * 10}
        </td>
        <td>
          {hits.filter((x) => x > 0).length}/{days.length}
        </td>
        <td>{days.reduce((sum, d) => sum + d[key][model].red, 0)}</td>
        <td>{avg(full.map((d) => d[key][model].ret))}</td>
        <td>{model === "Hybrid" ? "—" : [wins, days.length - wins - losses, losses].join(" / ")}</td>
      </tr>
    );
  }
  return (
    <section className="omega-learning pi" aria-label="Historical backtest">
      <header>
        <b>60-session backtest</b> · {older ? "16 Apr – 13 Jul 2026" : "29 Sep – 24 Dec 2026"}
      </header>
      <p>
        Historical simulation ·{" "}
        {proxy ? "Current sector map added for sensitivity only" : "Price and volume only"} · excluded from
        live learning
      </p>
      <p>
        <strong>
          Hybrid {count("Hybrid")} · Continuation {count("Continuation")} hits
        </strong>{" "}
        · Filter effect {impact > 0 ? "+" : ""}
        {impact} vs unfiltered. Paper experiment only.
      </p>
      <div className="pi-controls">
        <button
          type="button"
          className="validation-link"
          onClick={() => {
            showRanking(true);
          }}
        >
          Signal ranking
        </button>
        <button
          type="button"
          className="validation-link"
          onClick={() => {
            showSignals(true);
          }}
        >
          Phase 4 · early signals
        </button>
        <button
          className="validation-link"
          type="button"
          onClick={() => {
            showPhase(true);
          }}
        >
          Phase 2 · 250 sessions
        </button>
        <button
          type="button"
          className="validation-link"
          onClick={() => {
            expand(true);
          }}
        >
          250-session validation
        </button>
        <label>
          Window
          <select
            value={older ? "older" : "recent"}
            onChange={(e) => {
              setOlder(e.target.value === "older");
              setDate("");
              setSkip(false);
              setProxy(false);
            }}
          >
            <option value="recent">Sep – Dec 2026</option>
            <option value="older">Apr – Jul 2026</option>
          </select>
        </label>
        <label>
          Period
          <select
            value={date}
            onChange={(e) => {
              setDate(e.target.value);
              setSkip(false);
            }}
          >
            <option value="">All sessions</option>
            {[...data].reverse().map((d) => (
              <option key={d.day} value={d.day}>
                {d.day}
                {d.rebuilt ? " (rebuilt)" : ""}
              </option>
            ))}
          </select>
        </label>
        <label>
          Inputs
          <select
            disabled={older}
            value={proxy ? "sector" : "prices"}
            onChange={(e) => {
              setProxy(e.target.value === "sector");
            }}
          >
            <option value="prices">Price and volume</option>
            <option value="sector">Add sector proxy</option>
          </select>
        </label>
      </div>
      {!older && !date && (
        <label>
          <input
            type="checkbox"
            checked={skip}
            onChange={(e) => {
              setSkip(e.target.checked);
            }}
          />{" "}
          Exclude rebuilt 23 Dec from totals
        </label>
      )}
      <div className="omega-scroll" style={{ overflowX: "auto", marginTop: 10 }}>
        <table style={{ width: "100%", textAlign: "left", fontVariantNumeric: "tabular-nums" }}>
          <thead>
            <tr>
              <th>Model</th>
              <th>Leader hits</th>
              <th>Days with hits</th>
              <th>Flat / down</th>
              <th>Mean change</th>
              <th>Hybrid W / T / L</th>
            </tr>
          </thead>
          <tbody>{names.map(stats)}</tbody>
        </table>
      </div>
      <p>
        Mean close-to-close change across ten picks on {full.length} fully priced sessions. Equal-weight
        eligible universe on those days · {avg(full.map((d) => d.market))}. These are price changes before
        costs, not trading returns.
      </p>
      <p>
        Wins, ties and losses compare the hybrid’s daily hit count against each row. A hit means a pick
        finished among the ten eligible leaders.
      </p>
      <details>
        <summary>How the models differ and what is missing</summary>
        <p>
          Hybrid combines the four-ranking system’s Continuation, Primary and Adaptive lists with specialist
          votes. Unfiltered skips the rejection checks for unsupported surges, deep falls and weak historical
          patterns. Flat / down counts individual picks with no price gain. Each window starts with fresh
          learning history.
        </p>
        <p>
          Walk-forward fit using earlier sessions only. Primary was retrained every five sessions. Alternative
          rankings use the current overlap controls. Fixed weights hold the ensemble’s starting weights
          constant.
        </p>
        <p>
          No comparable historical news, filing, auction or point-in-time sector archive. The optional sector
          proxy uses current mappings. Provider adjustments and surviving listings may bias results. In the
          recent window the empty 23 Dec panel was rebuilt from previous bars and scored against closing
          observations. Excluding it changes totals only.
        </p>
      </details>
    </section>
  );
}
