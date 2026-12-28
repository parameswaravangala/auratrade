import { useState } from "react";
import { z } from "zod";

const num = z.number(),
  str = z.string(),
  maybe = num.nullish();
const time = z.iso.datetime();
const progress = z.object({
  at: time,
  version: z.literal("eod-1"),
  promotion: z.literal(false),
  plan: str,
  sessions: num,
  scored: num,
  paired: num,
  hits: num,
  warmup: num,
  window: num,
  weights: z.record(str, z.object({ days: num, excess: maybe, shift: num })),
  comparisons: z.array(z.object({ name: str, hits: num, better: num, worse: num })),
  recent: z.array(
    z.object({
      day: str,
      eligible: z.boolean(),
      exclusion: str,
      status: str,
      coverage: num,
      hits: maybe,
      avg: maybe,
      intraday: maybe,
      market: maybe,
      extended: maybe,
      extendedLeaders: maybe,
      threshold: maybe,
      regime: str,
      issued: time.nullish(),
      results: z.record(str, z.object({ hits: num, mean: maybe, added: str.array(), removed: str.array() })),
      details: z.array(
        z.object({
          symbol: str,
          result: str,
          rank: maybe,
          place: maybe,
          gain: maybe,
          intraday: maybe,
          notes: str.array(),
          detected: z.object({ at: time, gain: num, rank: num }).nullish(),
          evidence: z.object({
            move: maybe,
            volume: maybe,
            peer: maybe,
            sector: str.nullish(),
            headline: str.nullish(),
            seen: time.nullish(),
          }),
        }),
      ),
    }),
  ),
});
const pct = (x?: number | null) => (x == null ? "—" : (x > 0 ? "+" : "") + (100 * x).toFixed(2) + "%");
const ist = (x: string) => new Date(x).toLocaleTimeString("en-GB", { timeZone: "Asia/Kolkata" });
export function LearningProgress({ value, now }: { value: unknown; now: number }) {
  const [day, select] = useState("");
  const parsed = progress.safeParse(value);
  if (!parsed.success) return <p>Omega learning unavailable</p>;
  const p = parsed.data;
  const age = now - Date.parse(p.at);
  const r = p.recent.find((d) => d.day === day) ?? p.recent[0];
  return (
    <section className="omega-learning" aria-label="Omega learning progress">
      <header>
        <b>Omega learning</b>
        <span>Paper only · No automatic promotion · {ist(p.at)} IST</span>
      </header>
      {(age > 180000 || age < 0) && <p role="alert">Stale learning snapshot · {p.at}</p>}
      <p>
        Morning experiment · {p.plan} · {p.scored} scored of {p.sessions} reviews · {p.hits} hits in{" "}
        {10 * p.scored} official picks · {p.paired} paired sessions
      </p>
      {r && (
        <>
          <label>
            Session{" "}
            <select
              value={r.day}
              onChange={(e) => {
                select(e.target.value);
              }}
            >
              {p.recent.map((d) => (
                <option key={d.day}>{d.day}</option>
              ))}
            </select>
          </label>
          <p>
            {r.status} {r.issued && ist(r.issued) + " IST"} · {r.regime} · Coverage {pct(r.coverage)} ·{" "}
            {r.eligible ? "Included in learning" : "Excluded · " + r.exclusion}
          </p>
          {r.hits != null && (
            <>
              <strong>
                {r.hits}/10 hits · Picks {pct(r.avg)} · Open to close {pct(r.intraday)} · Universe{" "}
                {pct(r.market)}
              </strong>
              <p>
                Previous gain of at least 5% · {r.extended} picks and {r.extendedLeaders} actual leaders ·
                Tenth place closed at {pct(r.threshold)}
              </p>
            </>
          )}
          {r.details.length > 0 && (
            <details name="learning-review">
              <summary>What worked and what missed</summary>
              <p>
                Observed signals cannot prove a cause. First radar appearance uses saved top tens only. A dash
                means unavailable.
              </p>
              <div className="omega-scroll">
                <table>
                  <thead>
                    <tr>
                      {[
                        "Stock",
                        "Result",
                        "Morning rank",
                        "Final top 10",
                        "Close",
                        "From open",
                        "First radar · IST",
                        "Prior move",
                        "Volume vs prior",
                        "Sector / peers",
                        "Evidence",
                      ].map((h) => (
                        <th key={h}>{h}</th>
                      ))}
                    </tr>
                  </thead>
                  <tbody>
                    {r.details.map((x) => (
                      <tr key={x.symbol}>
                        <th>{x.symbol}</th>
                        <td>{x.result}</td>
                        <td>{x.rank ?? "—"}</td>
                        <td>{x.place ?? "—"}</td>
                        <td>{pct(x.gain)}</td>
                        <td>{pct(x.intraday)}</td>
                        <td>
                          {x.detected ? (
                            <>
                              {ist(x.detected.at)} · #{x.detected.rank} · {pct(x.detected.gain)}
                            </>
                          ) : (
                            "—"
                          )}
                        </td>
                        <td>{pct(x.evidence.move)}</td>
                        <td>{x.evidence.volume == null ? "—" : x.evidence.volume.toFixed(2) + "×"}</td>
                        <td>
                          {x.evidence.sector ?? "—"} · {pct(x.evidence.peer)}
                        </td>
                        <td>
                          {x.notes.join(" · ")}
                          {x.evidence.headline && (
                            <p>
                              {x.evidence.seen} · {x.evidence.headline}
                            </p>
                          )}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </details>
          )}
        </>
      )}
      <details name="learning-review">
        <summary>
          Learning memory · {Object.values(p.weights).filter((w) => w.shift !== 0).length} active adjustments
        </summary>
        <p>
          Adaptive ranking starts with exhaustion protection. Unconfirmed surges drop 20 places. Factor
          changes start after {p.warmup} qualifying days within the last {p.window} paired sessions. Positive
          shifts raise rank.
        </p>
        <div className="omega-scroll">
          <table>
            <thead>
              <tr>
                <th>Factor</th>
                <th>Days</th>
                <th>Mean return difference</th>
                <th>Rank shift</th>
              </tr>
            </thead>
            <tbody>
              {Object.entries(p.weights).map(([k, w]) => (
                <tr key={k}>
                  <th>{k}</th>
                  <td>{w.days}</td>
                  <td>{pct(w.excess)}</td>
                  <td>{w.shift}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </details>
      <details name="learning-review">
        <summary>Compare paper rankings</summary>
        <p>
          Better and worse count days with more or fewer hits than the official list. Changes show the
          selected session.
        </p>
        <div className="omega-scroll">
          <table>
            <thead>
              <tr>
                <th>Ranking</th>
                <th>Paired hits</th>
                <th>Better / worse</th>
                <th>Session hits</th>
                <th>Mean change</th>
                <th>Added / removed</th>
              </tr>
            </thead>
            <tbody>
              {p.comparisons.map((c) => {
                const result = r?.results[c.name];
                return (
                  <tr key={c.name}>
                    <th>{c.name}</th>
                    <td>{p.paired ? c.hits : "—"}</td>
                    <td>
                      {p.paired ? (
                        <>
                          {c.better} / {c.worse}
                        </>
                      ) : (
                        "—"
                      )}
                    </td>
                    <td>{result?.hits ?? "—"}</td>
                    <td>{pct(result?.mean)}</td>
                    <td>
                      {result ? (
                        <>
                          {result.added.join(", ") || "—"} / {result.removed.join(", ") || "—"}
                        </>
                      ) : (
                        "—"
                      )}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      </details>
    </section>
  );
}
