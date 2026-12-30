import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { z } from "zod";
import "./phase-five.css";
const n = z.number(),
  s = z.string(),
  opt = n.nullable();
const results = z.object({
  start: s,
  end: s,
  shared: s,
  cost: n,
  promotion: s,
  coverage: z.array(z.object({ minute: n, eligible: n, observed: n, leaders: n })),
  rows: z.array(
    z.object({
      window: n,
      minute: n,
      name: s,
      days: n,
      active: n,
      calls: n,
      hits: n,
      added: n,
      lost: n,
      priced: n,
      declines: n,
      gross: opt,
      net: opt,
      delay: opt,
      delayed: n,
    }),
  ),
});
const view = z.object({
  day: s,
  at: s,
  status: s,
  auction: z.object({ attempts: n, accepted: n, late: n, counts: z.record(s, n), picks: z.array(s) }),
  plans: z.array(
    z.object({
      at: s,
      minute: n,
      depth: n,
      picks: z.record(s, z.array(s)),
      details: z.record(
        s,
        z.object({ gain: n, recent: n, surge: n, net: n, flow: n, depth: z.boolean(), odds: n, success: n }),
      ),
    }),
  ),
  learning: z.array(
    z.object({
      minute: n,
      through: s.nullable(),
      days: n,
      rows: z.array(
        z.object({
          name: s,
          sessions: n,
          gate: s,
          latest: z.object({ hits: n, calls: n, declines: n, net: n, missed: z.array(s) }).nullable(),
        }),
      ),
    }),
  ),
});
const fmt = (v: number | null) => (v === null ? "—" : v.toFixed(3) + "%");
const pct = (a: number, b: number) => (b ? ((100 * a) / b).toFixed(2) + "%" : "—");
const times = [5, 10, 15, 20, 30];
const models = ["Discovery", "Leadership", "Momentum 5", "Rebound", "Boost", "Execution"];
const time = (m: number) => "09:" + String(15 + m);
function useReport<T>(path: string, schema: z.ZodType<T>, interval: number) {
  return useQuery({
    queryKey: ["omega", path],
    retry: false,
    refetchInterval: interval,
    queryFn: async ({ signal }) => {
      const res = await fetch("/" + path + ".json", { cache: "no-store", signal });
      if (!res.ok) throw Error("Missing report");
      return schema.parse(await res.json());
    },
  });
}
export function PhaseFive({ backtest, now }: { backtest: boolean; now: number }) {
  const report = useReport("phase5-summary", results, 90000);
  const paper = useReport("phase5-live", view, 30000);
  return (
    <section className="p5">
      <details open={backtest}>
        <summary>Phase 5 · Paper research</summary>
        {paper.data ? <Paper data={paper.data} now={now} /> : <p>Paper observer unavailable</p>}
        {backtest &&
          (report.data ? (
            <Study data={report.data} />
          ) : (
            <p>{report.isError ? "Replay unavailable" : "Loading replay…"}</p>
          ))}
      </details>
    </section>
  );
}
export function Study({ data }: { data: z.infer<typeof results> }) {
  const [minute, at] = useState(30);
  const [period, windowSize] = useState(250);
  const [full, toggle] = useState(false);
  const rows = data.rows.filter((r) => r.minute === minute && r.window === period);
  const coverage = data.coverage.find((c) => c.minute === minute);
  const best = rows.filter((r) => models.includes(r.name)).sort((a, b) => b.hits - a.hits)[0];
  const gain = rows.find((r) => r.name === "Gain");
  return (
    <>
      <div className="p5-controls">
        <label>
          Checkpoint{" "}
          <select
            value={minute}
            onChange={(e) => {
              at(Number(e.target.value));
            }}
          >
            {times.map((t) => (
              <option key={t} value={t}>
                {time(t)}
              </option>
            ))}
          </select>
        </label>
        <label>
          Replay{" "}
          <select
            value={period}
            onChange={(e) => {
              windowSize(Number(e.target.value));
            }}
          >
            <option value={250}>250 sessions</option>
            <option value={190}>190 shared sessions</option>
          </select>
        </label>
        <label>
          <input
            type="checkbox"
            checked={full}
            onChange={(e) => {
              toggle(e.target.checked);
            }}
          />{" "}
          More metrics
        </label>
      </div>
      <p>
        {period === 250 ? data.start : data.shared} – {data.end} · {data.promotion}
      </p>
      {best && gain && (
        <p>
          <strong>{best.name}</strong> found {best.hits} closing leaders vs {gain.hits} by current gain.{" "}
          {best.added} additional, {best.lost} displaced.
        </p>
      )}
      <div className="momentum-scroll p5-table">
        <table aria-label="Phase 5 comparison">
          <thead>
            <tr>
              {[
                "Ranking",
                "Active / days",
                "Picks",
                "Hits",
                "Precision",
                "Declined",
                "Net",
                ...(full ? ["Gross", "Priced", "Added", "Lost", "Net +1 min", "Delayed prices"] : []),
              ].map((h) => (
                <th scope="col" key={h}>
                  {h}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {rows.map((r) => (
              <tr key={r.name} data-featured={models.includes(r.name)}>
                <th scope="row">{r.name}</th>
                <td>
                  {r.active} / {r.days}
                </td>
                <td>{r.calls}</td>
                <td>{r.hits}</td>
                <td>{pct(r.hits, r.calls)}</td>
                <td>{pct(r.declines, r.priced)}</td>
                <td>{fmt(r.net)}</td>
                {full && (
                  <>
                    <td>{fmt(r.gross)}</td>
                    <td>{r.priced}</td>
                    <td>{r.added}</td>
                    <td>{r.lost}</td>
                    <td>{fmt(r.delay)}</td>
                    <td>{r.delayed}</td>
                  </>
                )}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <p>
        Shaded rows are Phase 5. Net subtracts {data.cost.toFixed(2)}% per priced pick.{" "}
        {minute !== 30
          ? "Select 09:45 for the five original rankings."
          : "Phase 4 starts after 60 days. Frozen versions cover only the last 60."}
      </p>
      <details>
        <summary>How to interpret these results</summary>
        <p>
          Cold rows restart Phase 4 from zero observations. Other Phase 4 rows preserve original warm-up
          periods. Gain sorts the current move. Discovery searches outside the top ten. Leadership estimates
          closing rank. Momentum 5 looks for continuation, Rebound for recovery. Boost learns from prior
          returns. Execution skips weak or costly setups.
        </p>
        <p>
          Hits are closing top-ten matches. Added and lost compare against Gain. Active days may be fewer than
          days tested. Prices use the next minute open and official close. Delay shifts entry one minute
          later. Times are relative to the opening on special sessions.
        </p>
        <p>
          Historical auction and depth snapshots were unavailable. Execution uses turnover and price range as
          proxies. Costs are illustrative. No fills are assumed. Intraday Signal was reconstructed.
        </p>
        {coverage && (
          <p>
            Full archive · {coverage.observed.toLocaleString()} of {coverage.eligible.toLocaleString()}{" "}
            stock-days observed · {coverage.leaders} of 2,500 leaders visible.
          </p>
        )}
      </details>
    </>
  );
}
function Paper({ data, now }: { data: z.infer<typeof view>; now: number }) {
  const [chosen, choose] = useState(0);
  const t = chosen || data.plans.at(-1)?.minute || 5;
  const p = data.plans.find((x) => x.minute === t);
  const learning = data.learning.find((x) => x.minute === t);
  const age = now - Date.parse(data.at);
  const a = data.auction;
  return (
    <details>
      <summary>
        {!Number.isFinite(age) || age > 150000 || age < -5000 ? "Stale · " : null}
        {data.day} · {data.status}
      </summary>
      <p>
        Radar snapshots · Paper only · Updated{" "}
        {new Date(data.at).toLocaleTimeString("en-IN", { timeZone: "Asia/Kolkata" })} IST
      </p>
      <details>
        <summary>
          Auction · {a.attempts} attempts · {a.accepted} accepted observations · {a.late} late
        </summary>
        <p>
          {Object.entries(a.counts)
            .map(([k, v]) => k + " " + String(v))
            .join(" · ") || "No diagnostics yet"}
        </p>
        <p>{a.picks.join(", ") || "No confirmed auction picks"}</p>
      </details>
      <label>
        Paper checkpoint{" "}
        <select
          value={chosen}
          onChange={(e) => {
            choose(Number(e.target.value));
          }}
        >
          <option value={0}>Latest</option>
          {times.map((m) => (
            <option value={m} key={m}>
              {time(m)}
            </option>
          ))}
        </select>
      </label>
      {p ? (
        <>
          <p>
            Recorded {new Date(p.at).toLocaleTimeString("en-IN", { timeZone: "Asia/Kolkata" })} IST · Depth
            passed for {p.depth} symbols
          </p>
          {Object.entries(p.picks).map(([name, picks]) => (
            <details key={name}>
              <summary>
                {name} · {picks.length} picks
              </summary>
              <ol>
                {picks.map((symbol) => {
                  const x = p.details[symbol];
                  return (
                    <li key={symbol}>
                      <b>{symbol}</b>
                      {x && (
                        <>
                          {" "}
                          · Move {fmt(x.gain)} · Recent {fmt(x.recent)} · Volume {x.surge.toFixed(2)}× ·
                          Estimated leader odds {pct(x.odds, 1)} � Estimated net {fmt(x.net)} ·{" "}
                          {x.depth ? "Depth imbalance " + x.flow.toFixed(2) : "Depth unconfirmed"}
                        </>
                      )}
                    </li>
                  );
                })}
              </ol>
            </details>
          ))}
        </>
      ) : (
        <p>No confirmed checkpoint yet.</p>
      )}
      {learning && (
        <details>
          <summary>
            Learning · {learning.days} reviews {learning.through || ""}
          </summary>
          <p>
            Net per ten slots from recorded snapshot to close, with unused slots in cash. Review requires at
            least 60 complete paper sessions.
          </p>
          {learning.rows.map((r) => (
            <details key={r.name}>
              <summary>
                {r.name} · {r.sessions} complete · {r.gate}
              </summary>
              {r.latest && (
                <p>
                  {r.latest.hits}/{r.latest.calls} hits · {r.latest.declines} declined · {fmt(r.latest.net)}{" "}
                  net · Missed {r.latest.missed.join(", ") || "none"}
                </p>
              )}
            </details>
          ))}
        </details>
      )}
    </details>
  );
}
