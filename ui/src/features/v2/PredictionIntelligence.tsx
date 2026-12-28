import { useState } from "react";
import { z } from "zod";
const s = z.string(),
  n = z.number(),
  scores = z.record(s, n);
const report = z.object({
  day: s,
  asof: s,
  updated: s,
  at: s.optional(),
  auctionAt: s.optional(),
  depth: n,
  covered: n,
  eligible: n,
  mapped: n,
  ranked: n,
  stories: n,
  lists: z.record(s, s.array()),
  warnings: s.array(),
  varying: s.array(),
  coefficients: scores,
  weights: scores,
  notes: z.record(s, s),
  missing: z.record(s, s),
  history: z.array(
    z.object({ day: s, hits: scores, sizes: scores, returns: z.record(s, n.nullable()), misses: s.array() }),
  ),
});
const board = z.object({ current: z.object({ day: s, top: s.array(), phase: s, gains: scores }) });
const clock = (v: string) => new Date(v).toLocaleTimeString("en-GB", { timeZone: "Asia/Kolkata" });
export function PredictionIntelligence({
  value,
  comparison,
  now,
}: {
  value: unknown;
  comparison: unknown;
  now: number;
}) {
  const [query, setQuery] = useState("");
  const [choice, setChoice] = useState("Ensemble");
  const result = report.safeParse(value);
  const live = board.safeParse(comparison);
  if (!result.success)
    return (
      <p>
        Waiting for prediction intelligence. Morning paper results require a confirmed forecast and pre-open
        inputs.
      </p>
    );
  const p = result.data;
  const today = new Date(now + 19800000).toISOString().slice(0, 10);
  const stale = today !== p.day || now - Date.parse(p.updated) > 300000;
  const snapshot = live.success && live.data.current.day === p.day ? live.data.current : undefined;
  const top = snapshot?.top.length === 10 ? snapshot.top : [];
  const symbol = query.trim().toUpperCase();
  const selected = p.lists[choice] ?? [];
  const names = symbol ? [symbol] : selected;
  const matches = (list: string[]) => list.filter((v) => top.includes(v)).length;
  const prior = p.history;
  const entries = Object.entries(p.lists);
  return (
    <section className="omega-learning pi" aria-label="Prediction intelligence">
      <header>
        <b>Prediction intelligence</b> · {p.day} ·{" "}
        {p.at ? "Paper forecast " + clock(p.at) + " IST" : "Replay only · excluded from learning"}
      </header>
      {stale && <p role="alert">Updates overdue. Showing saved data.</p>}
      <p>
        Inputs through {clock(p.asof)} IST · {p.covered}/{p.eligible} passed data checks · {p.varying.length}
        /5 features vary · {prior.length} forward closes
      </p>
      <details>
        <summary>Data health · {p.warnings.length} warnings</summary>
        <p>
          Sector mapping {p.mapped}/{p.ranked} · {p.stories} screened stocks with exchange filings ·{" "}
          {p.varying.join(", ") || "No variation"}
        </p>
        <p>{p.warnings.join(" · ") || "No feed warnings"}</p>
        <p>
          Depth snapshots {p.depth} ·{" "}
          {p.auctionAt
            ? "Separate auction depth list " + clock(p.auctionAt) + " IST"
            : "No confirmed auction list"}
          . Order imbalance is a proxy. No indicative auction price is assumed.
        </p>
      </details>
      <div className="pi-controls">
        <label>
          Model{" "}
          <select
            value={choice}
            onChange={(e) => {
              setChoice(e.target.value);
            }}
          >
            {entries.map(([k, v]) => (
              <option key={k} value={k}>
                {k} ({v.length})
              </option>
            ))}
          </select>
        </label>
        <label>
          Find a stock{" "}
          <input
            type="search"
            placeholder="Symbol"
            value={query}
            onChange={(e) => {
              setQuery(e.target.value);
            }}
          />
        </label>
      </div>
      <p>
        {symbol
          ? "Ranks across all models"
          : top.length
            ? String(matches(selected)) +
              " leaders in " +
              String(selected.length) +
              " picks · " +
              (snapshot?.phase ?? "")
            : "Awaiting eligible market leaders"}{" "}
        · Expand for reasons
      </p>
      {names.map((v, i) => (
        <details key={v}>
          <summary>
            {symbol ? "" : String(i + 1) + ". "}
            {v} {top.includes(v) ? " · Top ten" : ""}
          </summary>
          <p>{p.notes[v] ?? p.missing[v] ?? "Outside the recorded universe"}</p>
          <p>
            {entries
              .filter(([, a]) => a.includes(v))
              .map(([k, a]) => k + " #" + String(a.indexOf(v) + 1))
              .join(" · ") || "Outside all shortlists"}
          </p>
        </details>
      ))}
      <details>
        <summary>Compare models and missed leaders</summary>
        <p>
          Primary remains fixed. Short history is a separate watchlist. The ensemble uses weighted ranks from
          the other pre-open models.
        </p>
        {entries.map(([k, v]) => (
          <p key={k}>
            <strong>{k}</strong> ·{" "}
            {top.length ? String(matches(v)) + " hits from " + String(v.length) : "Pending"} ·{" "}
            {v.filter((x) => top.includes(x)).join(", ")}
          </p>
        ))}
        {top.length > 0 && (
          <p>Outside ensemble · {top.filter((v) => !p.lists.Ensemble?.includes(v)).join(", ") || "None"}</p>
        )}
      </details>
      <details>
        <summary>Learning and daily closes · {prior.length} sessions</summary>
        <p>
          Feature adjustments start after 10 scored sessions. Model weights adjust after 20 paired full lists.
          Up to 60 completed sessions count. Paper only.
        </p>
        <p>
          {Object.entries(p.coefficients)
            .map(([k, v]) => k + " " + v.toFixed(2))
            .join(" · ")}
        </p>
        {Object.entries(p.weights).map(([k, w]) => (
          <p key={k}>
            {k} · weight {w.toFixed(2)} · {prior.filter((r) => r.sizes[k] === 10).length}/20 paired sessions
          </p>
        ))}
        {prior.map((r) => (
          <details key={r.day}>
            <summary>
              {r.day} · Ensemble {r.hits.Ensemble} vs primary {r.hits.Primary}
            </summary>
            {Object.entries(r.hits).map(([k, h]) => {
              const ret = r.returns[k];
              return (
                <p key={k}>
                  {k} · {h}/{r.sizes[k]} · {ret == null ? "Return unavailable" : (ret * 100).toFixed(2) + "%"}
                </p>
              );
            })}
            <p>Missed · {r.misses.join(", ") || "None"}</p>
          </details>
        ))}
      </details>
    </section>
  );
}
