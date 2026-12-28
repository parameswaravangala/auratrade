import { z } from "zod";
const str = z.string(),
  n = z.number(),
  t = z.iso.datetime();
const metric = z.object({ symbol: str, value: n });
const map = z.record(str, n);
const lab = z.object({
  version: z.literal("lab-1"),
  at: t,
  inputs: t,
  day: str,
  prior: str,
  status: str,
  regime: str,
  regimeDays: n,
  sessions: n,
  weights: map,
  counts: map,
  rule: map,
  nextRule: map,
  accumulation: metric.array(),
  rotation: metric.array(),
  accumulated: n,
  rotating: n,
  eventCount: n,
  sized: n,
  matches: n,
  alertCount: n,
  events: z.array(
    z.object({ symbol: str, kind: str, amount: n, ratio: n.nullable(), headline: str, source: str, seen: t }),
  ),
  sectors: z.array(z.object({ name: str, n: n, move: n, change: n, breadth: n })),
  patterns: z.array(z.object({ symbol: str, dates: str.array(), mean: n })),
  news: z.record(str, z.object({ days: n, excess: n, shift: n })),
  alerts: z.array(z.object({ symbol: str, at: t, rank: n, minutes: n, gain: n, since: n, volume: n })),
  trials: z.array(
    z.object({ name: str, active: z.boolean(), days: n, hits: n, better: n, worse: n, picks: str.array() }),
  ),
  recent: z.array(
    z.object({
      day: str,
      regime: str,
      hits: map,
      alerts: n,
      detected: str.array(),
      after: n.nullable(),
      rule: map,
      active: str.array(),
    }),
  ),
});
const pct = (x: number) => (x * 100).toFixed(2) + "%";
const time = (s: string) => new Date(s).toLocaleTimeString("en-GB", { timeZone: "Asia/Kolkata" });
const rule = (r: Record<string, number>) =>
  Object.entries(r)
    .map(([k, v]) => (v > 0 ? "Boost " : "Discount ") + k)
    .join(" · ") || "Waiting for recurring misses";
export function ResearchLab({ value, now }: { value: unknown; now: number }) {
  const parsed = lab.safeParse(value);
  if (!parsed.success || parsed.data.day !== new Date(now + 19800000).toISOString().slice(0, 10))
    return <p>Research lab · No current session snapshot</p>;
  const p = parsed.data;
  const stale = now - Date.parse(p.at) > 180000 || now < Date.parse(p.at);
  return (
    <section className="omega-learning omega-lab" aria-label="Omega research lab">
      <header>
        <b>Research lab · {p.day}</b>
        <span>
          Paper only · {p.status} · {time(p.at)} IST
        </span>
      </header>
      {stale && <p role="alert">Research snapshot overdue. Alerts may be incomplete.</p>}
      <p>
        {p.sessions} scored sessions · Inputs through {time(p.inputs)} IST · Previous close {p.prior}.
        Experiments leave the four morning rankings unchanged.
      </p>
      <div className="lab-grid">
        <details name="lab-section">
          <summary>
            Catalysts · {p.sized} of {p.eventCount} sized
          </summary>
          <p>
            Reported amounts relative to company market value. A dash means size is unknown. Up to 15 events
            shown.
          </p>
          {p.events.map((e) => (
            <p key={e.symbol + e.kind}>
              <strong>
                {e.symbol} · {e.kind}
              </strong>{" "}
              · {e.amount > 0 ? "₹" + String(e.amount) + " cr" : "—"} · {e.ratio == null ? "—" : pct(e.ratio)}
              <br />
              {e.source} · {new Date(e.seen).toLocaleString("en-GB", { timeZone: "Asia/Kolkata" })} IST ·{" "}
              {e.headline}
            </p>
          ))}
        </details>
        <details name="lab-section">
          <summary>Accumulation · {p.accumulated} candidates</summary>
          <p>
            Two rising closes below 5% each. Both volumes reached at least 1.3× the preceding four-session
            median. This cannot identify the buyer.
          </p>
          {p.accumulation.map((x) => (
            <p key={x.symbol}>
              {x.symbol} · {x.value.toFixed(2)}× minimum volume
            </p>
          ))}
        </details>
        <details name="lab-section">
          <summary>Sector rotation · {p.rotating} laggards</summary>
          <p>
            At least five other peers, 60% rising, mean gain ≥1% and accelerating. Leading groups by change in
            daily return
          </p>
          {p.sectors.map((g) => (
            <p key={g.name}>
              {g.name} ({g.n}) · {pct(g.move)} · {pct(g.breadth)} rising
            </p>
          ))}
          {p.rotation.map((x) => (
            <p key={x.symbol}>
              {x.symbol} · peers {pct(x.value)}
            </p>
          ))}
        </details>
        <details name="lab-section">
          <summary>News impact · {Object.keys(p.news).length} categories</summary>
          <p>
            Daily excess close returns by event. Adjustments start with five observed sessions per category.
          </p>
          {Object.entries(p.news).map(([k, v]) => (
            <p key={k}>
              {k} · {v.days} days · {pct(v.excess)} · rank adjustment {v.shift}
            </p>
          ))}
        </details>
        <details name="lab-section">
          <summary>Historical patterns · {p.matches} matches</summary>
          <p>
            Five similar prior sessions for each stock using volatility, returns, momentum and volume.
            Includes reconstructed history. Shown after the research freeze.
          </p>
          {p.patterns.map((x) => (
            <p key={x.symbol}>
              {x.symbol} · mean return {pct(x.mean)} · {x.dates.join(", ")}
            </p>
          ))}
        </details>
        <details name="lab-section">
          <summary>Market regime · {p.regime}</summary>
          <p>
            Based on breadth and absolute moves at the previous close. {p.regimeDays} comparable sessions.
            Each factor needs five active days in this regime.
          </p>
          {Object.entries(p.weights).map(([k, w]) => (
            <p key={k}>
              {k} · {p.counts[k] ?? 0} active days · weight {w.toFixed(2)}
            </p>
          ))}
        </details>
        <details name="lab-section">
          <summary>Intraday alerts · {p.alertCount} observed</summary>
          <p>
            First 30 qualifying observations from the radar’s top 50. Requires 90% coverage, gains of 2% from
            the previous close and 1% from open, and elevated volume. Times are first observations.
          </p>
          {p.alerts.map((x) => (
            <p key={x.symbol}>
              <strong>{x.symbol}</strong> · {time(x.at)} IST · {x.minutes} min after open · #{x.rank} ·{" "}
              {pct(x.gain)} · {pct(x.since)} from open · {pct(x.volume)} of prior volume
            </p>
          ))}
        </details>
        <details name="lab-section">
          <summary>Hypothesis testing · {p.sessions} reviews</summary>
          <p>
            After three recurring differences between misses and incorrect picks, test up to two factor
            changes on later sessions.
          </p>
          <p>Current · {rule(p.rule)}</p>
          <p>Next candidate · {rule(p.nextRule)}</p>
        </details>
      </div>
      <details name="lab-section">
        <summary>Paper rankings and performance</summary>
        <p>
          Totals cover active days only. Better / worse compares hits against Primary on the same days. No
          automatic promotion.
        </p>
        <div className="omega-scroll">
          <table>
            <thead>
              <tr>
                <th>Experiment</th>
                <th>Days</th>
                <th>Hits / 10 avg</th>
                <th>Better / worse</th>
                <th>Confirmed list</th>
              </tr>
            </thead>
            <tbody>
              {p.trials.map((x) => (
                <tr key={x.name}>
                  <th>{x.name}</th>
                  <td>{x.days}</td>
                  <td>{x.days ? (x.hits / x.days).toFixed(2) : "—"}</td>
                  <td>
                    {x.days ? (
                      <>
                        {x.better} / {x.worse}
                      </>
                    ) : (
                      "—"
                    )}
                  </td>
                  <td>{p.status !== "Confirmed" ? "—" : x.active ? x.picks.join(", ") : "No adjustment"}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        {p.recent.map((r) => (
          <p key={r.day}>
            {r.day} · {r.regime} ·{" "}
            {["primary", ...r.active].map((k) => k + " " + String(r.hits[k])).join(" · ")} ·{" "}
            {r.detected.length} leaders in {r.alerts} alerts · Mean move after alert{" "}
            {r.after == null ? "—" : pct(r.after)} · {rule(r.rule)}
          </p>
        ))}
      </details>
    </section>
  );
}
