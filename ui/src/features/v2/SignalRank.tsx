import { useState } from "react";
import { z } from "zod";
import study from "./rankStudy.json";

const n = z.number(),
  s = z.string();
const row = z.object({
  symbol: s,
  first: s,
  score: n,
  gain: n,
  move: n,
  multiple: n,
  turnover: n,
  breadth: n.nullable(),
  sector: s,
  event: s,
  parts: z.object({ acceleration: n, liquidity: n, strength: n, room: n, sector: n, catalyst: n }),
});
const report = z.object({
  day: s,
  updated: s,
  status: s,
  receipt: s.optional(),
  scan: s.optional(),
  candidates: n.optional(),
  eligible: n.optional(),
  observed: n.optional(),
  rows: row.array().max(10),
  review: z.object({ hits: s.array(), remaining: n.nullable(), priced: n }).optional(),
});
const time = (v: string) => new Date(v).toLocaleTimeString("en-GB", { timeZone: "Asia/Kolkata" });
const pct = (v: number | null) => (v === null ? "—" : (v * 100).toFixed(3) + "%");
export function SignalRank({ value, now }: { value: unknown; now: number }) {
  const parsed = report.safeParse(value);
  if (!parsed.success) return <p>09:45 IST signal ranking · feed unavailable</p>;
  const p = parsed.data;
  const age = now - Date.parse(p.updated);
  return (
    <section aria-label="Intraday signal ranking" className="omega-learning pi">
      <details>
        <summary>
          09:45 IST signal ranking · {p.status}{" "}
          {p.rows.length > 0 && " · " + String(p.rows.length) + (p.rows.length === 1 ? " pick" : " picks")}
        </summary>
        <p>
          {p.day} · paper only · updated {time(p.updated)} IST.{" "}
          {p.receipt && "Confirmed " + time(p.receipt) + " IST."}
        </p>
        {(age > 180000 || age < -5000) && <p role="alert">Updates overdue. Showing saved ranking.</p>}
        {p.scan ? (
          <p>
            {p.candidates} early volume alerts · {p.observed}/{p.eligible} eligible stocks observed at{" "}
            {time(p.scan)} IST.
          </p>
        ) : (
          <p>
            Scans start at 09:15. A timely receipt locks up to ten qualifying stocks. The morning forecasts
            stay unchanged.
          </p>
        )}
        {p.review && (
          <p>
            Close · {p.review.hits.length}/{p.rows.length} leaders · mean change {pct(p.review.remaining)}{" "}
            across {p.review.priced} priced picks.
          </p>
        )}
        {p.rows.map((x, i) => (
          <details key={x.symbol}>
            <summary>
              {i + 1}. {x.symbol} · {x.score.toFixed(1)} pts · +{x.gain.toFixed(2)}%{" "}
              {p.review?.hits.includes(x.symbol) && " · Leader"}
            </summary>
            <p>
              First alert {time(x.first)} IST · volume rate {x.multiple}× · estimated turnover ₹
              {(x.turnover / 1e7).toFixed(2)} crore · {x.move.toFixed(2)}% since open.
            </p>
            <p>
              {x.breadth === null
                ? "Insufficient sector data · neutral"
                : x.sector + " · " + (x.breadth * 100).toFixed(0) + "% of peers above open"}{" "}
              · {x.event || "No qualifying filing"}
            </p>
            <p>
              Points · acceleration {x.parts.acceleration}, liquidity {x.parts.liquidity}, strength{" "}
              {x.parts.strength}, room {x.parts.room}, sector {x.parts.sector}, filing {x.parts.catalyst}.
            </p>
          </details>
        ))}
        <p>
          Room declines as the gain rises from 5% to 15%. Scores rank evidence and do not estimate future
          returns.
        </p>
      </details>
    </section>
  );
}

export function RankStudy({ back }: { back: () => void }) {
  const [one, change] = useState(false);
  const [matched, match] = useState(true);
  const r = one ? study.one : study.five;
  const rows = r.rows.filter(
    (x) =>
      x.name !== "No sector" &&
      (one || x.name === "Ranked" || x.name === "First ten" || x.name.startsWith("Matched ") === matched),
  );
  const best = r.rows.find((x) => x.name === "Ranked");
  const first = r.rows.find((x) => x.name === "First ten");
  if (!best || !first) return null;
  return (
    <section className="omega-learning pi" aria-label="Signal ranking backtest">
      <header>
        <b>Signal ranking · 09:45 IST</b> · {r.start}
        {!one && " to " + r.end}
      </header>
      <div className="pi-controls">
        <button className="validation-link" type="button" onClick={back}>
          Back to studies
        </button>
        <label>
          Replay
          <select
            value={one ? "one" : "five"}
            onChange={(e) => {
              change(e.target.value === "one");
            }}
          >
            <option value="five">57 days · 5-minute bars</option>
            <option value="one">28 Dec · minute scans</option>
          </select>
        </label>
        {!one && (
          <label>
            Controls
            <select
              value={matched ? "matched" : "original"}
              onChange={(e) => {
                match(e.target.value === "matched");
              }}
            >
              <option value="matched">Same stock universe</option>
              <option value="original">Original morning lists</option>
            </select>
          </label>
        )}
      </div>
      <p>
        <strong>
          {best.hits} leaders vs {first.hits} in the first ten alerts
        </strong>{" "}
        · {r.extra} absent from all four original lists. Ranked precision{" "}
        {((100 * best.hits) / best.slots).toFixed(2)}% · {best.slots - best.hits} other picks.
      </p>
      <div className="omega-scroll">
        <table className="validation-table">
          <thead>
            <tr>
              <th>Ranking</th>
              <th>Hits</th>
              <th>Precision</th>
              <th>Mean move</th>
            </tr>
          </thead>
          <tbody>
            {[...rows].reverse().map((x) => (
              <tr key={x.name}>
                <th scope="row">{x.name.replace("Matched ", "")}</th>
                <td>
                  {x.hits}/{x.slots}
                </td>
                <td>{((100 * x.hits) / x.slots).toFixed(2)}%</td>
                <td>{x.priced === x.slots ? pct(x.remaining) : "—"}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <p>
        Mean move from the cutoff to close before costs. A dash means incomplete pricing.{" "}
        {one
          ? "One retrospective session only."
          : "The five-minute simulation cannot validate live minute timing."}
      </p>
      <details>
        <summary>Which stocks were compared?</summary>
        <p>
          {r.coverage} stocks per day on average · {r.reachable} of {10 * r.days} closing leaders within
          coverage · {r.candidates} alerts by cutoff.
        </p>
        <p>
          {one
            ? "Archived published scans approximate quote receipt. The four controls use the recorded morning lists."
            : matched
              ? "The four methods were rerun using morning scores restricted to stocks with intraday coverage at 09:45. These are simulated controls."
              : "Morning lists used a broader universe. Most picks lack five-minute prices. Compare hit counts with that difference in mind."}
        </p>
        <p>
          Ranking uses later observations than morning forecasts. First ten sorts by earliest alert, then
          acceleration. Simultaneous alerts break remaining ties alphabetically. The current sector map may
          introduce hindsight bias. Historical filings use NSE dissemination time as a proxy for availability.
        </p>
      </details>
      {!one && (
        <details>
          <summary>Uncertainty and sector sensitivity</summary>
          <p>
            95% intervals for additional leaders per day vs each control, using 2,000 paired five-session
            block resamples.
          </p>
          {rows
            .filter((x) => x.name !== "Ranked")
            .map((x) => (
              <p key={x.name}>
                {x.name.replace("Matched ", "")} · {x.interval.join(" to ")}
              </p>
            ))}
          <p>
            Removing sector scores produced {r.rows.find((x) => x.name === "No sector")?.hits} hits. Reused
            research data · no independent validation.
          </p>
        </details>
      )}
    </section>
  );
}
