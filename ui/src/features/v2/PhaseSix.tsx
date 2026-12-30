import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { z } from "zod";
import "./phase-five.css";

const n = z.number(),
  s = z.string(),
  rows = z.array(
    z.object({ name: s, minute: n, days: n, calls: n, priced: n, declines: n, hits: n, total: n, net: n }),
  );
const result = z.object({
  start: s,
  end: s,
  days: n,
  rows,
  recent: rows,
  paths: z.array(z.tuple([n, n, n, n])),
  gates: z.record(s, n),
  coverage: z.array(n),
});
const live = z.object({
  day: s,
  at: s,
  status: s,
  plans: z.record(
    s,
    z.object({ at: s, picks: z.record(s, z.array(s)), why: z.record(s, s), winner: s.optional() }),
  ),
  watch: z.record(s, s).optional(),
  exclusions: z.record(s, s).optional(),
  last: s.nullable().optional(),
  review: z.record(s, z.object({ hits: n, calls: n, net: n.nullable() })).optional(),
});
const label = (t: number) => (t === 0 ? "Before open" : t === 5 ? "09:20" : "09:45");
const pct = (x: number, count: number) => (count ? (x / count).toFixed(2) + "%" : "—");
function usePaper<T>(path: string, schema: z.ZodType<T>, interval: number) {
  return useQuery({
    queryKey: ["phase6", path],
    refetchInterval: interval,
    retry: false,
    queryFn: async ({ signal }) => {
      const response = await fetch("/phase6-" + path + ".json", { cache: "no-store", signal });
      if (!response.ok) throw Error("Unavailable");
      return schema.parse(await response.json());
    },
  });
}
export function Comparison({ data }: { data: z.infer<typeof result> }) {
  const [t, setT] = useState(30),
    [recent, setRecent] = useState(false);
  const items = (recent ? data.recent : data.rows)
    .filter((r) => r.minute === t)
    .sort((a, b) => b.hits / b.days - a.hits / a.days);
  const base = items.find((r) => r.name === "Gain");
  return (
    <>
      <div className="p5-controls">
        <label>
          Decision{" "}
          <select
            value={t}
            onChange={(e) => {
              setT(Number(e.target.value));
            }}
          >
            {[0, 5, 30].map((v) => (
              <option key={v} value={v}>
                {label(v)}
              </option>
            ))}
          </select>
        </label>
        <label>
          <input
            type="checkbox"
            checked={recent}
            onChange={(e) => {
              setRecent(e.target.checked);
            }}
          />{" "}
          Latest 250 only
        </label>
      </div>
      <p>
        {recent ? "Latest 250 sessions" : data.start + " – " + data.end} ·{" "}
        {base ? "Gain found " + String(base.hits) + " leaders." : "Gain needs opening prices."} Hits count
        closing top-ten names. Returns use priced picks from the next bar to close, less 0.20% round trip for
        net. P6 Exit uses its chosen horizon.
      </p>
      <div className="momentum-scroll p5-table">
        <table>
          <thead>
            <tr>
              {["Ranking", "Days", "Hits", "Hits/day", "Priced / picks", "Declined", "Gross", "Net"].map(
                (v) => (
                  <th key={v}>{v}</th>
                ),
              )}
            </tr>
          </thead>
          <tbody>
            {items.map((r) => (
              <tr key={r.name}>
                <th>{r.name}</th>
                <td>{r.days}</td>
                <td>{r.hits}</td>
                <td>{(r.hits / r.days).toFixed(2)}</td>
                <td>
                  {r.priced} / {r.calls}
                </td>
                <td>{pct(100 * r.declines, r.priced)}</td>
                <td>{pct(r.total, r.priced)}</td>
                <td>{pct(r.net, r.priced)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <details>
        <summary>Learning and coverage · full study</summary>
        <p>
          09:45 complete histories {data.coverage[1]} / {data.coverage[0]} · reachable leaders{" "}
          {data.coverage[2]} / {10 * data.days}. The first 500 sessions use reconstructed controls and
          adjusted price history. Current sector mappings, surviving stocks and missing filings can bias the
          comparison. No historical auction depth or guaranteed fills.
        </p>
        <p>
          Research choices after testing past 40 and 20 day windows{" "}
          {Object.entries(data.gates)
            .map(([k, v]) => k + " × " + String(v))
            .join(", ")}
          . Paper only.
        </p>
        <p>P6 Combined at 09:45 · estimated vs observed chance of clearing costs</p>
        {data.paths.map(([count, forecast, actual], j) => (
          <p key={j}>
            {[5, 15, 30, 60][j]} min · {pct(100 * forecast, count)} vs {pct(100 * actual, count)} · {count}{" "}
            observations
          </p>
        ))}
        <p>
          Morning uses filings, similar events, buying pressure and correlated sector peers. Flow compares
          volume at the same minute. Paths learns from prior outcomes. Exit held tracks the same picks to
          close. Missing prices are excluded from returns.
        </p>
      </details>
    </>
  );
}
export function PhaseSix({ backtest, now }: { backtest: boolean; now: number }) {
  const study = usePaper("summary", result, 300000),
    current = usePaper("live", live, 20000);
  const a = current.data;
  const age = a ? now - Date.parse(a.at) : Infinity;
  return (
    <section className="p5">
      <details open={backtest}>
        <summary>
          Phase 6 · {study.data?.days ?? "Pending"} sessions ·{" "}
          {current.isError || !a
            ? "Live unavailable"
            : !Number.isFinite(age) || age > 90000 || age < -5000
              ? "Stale"
              : a.status}
        </summary>
        {!backtest && a && (
          <>
            <p>
              {a.day} · {new Date(a.at).toLocaleTimeString("en-IN", { timeZone: "Asia/Kolkata" })} IST · Paper
              only · radar snapshots approximate bars. Volume needs five prior sessions.
            </p>
            {Object.entries(a.plans).map(([t, p]) => (
              <details key={t}>
                <summary>
                  {label(+t)} · {p.winner ?? "Morning"} ·{" "}
                  {new Date(p.at).toLocaleTimeString("en-IN", { timeZone: "Asia/Kolkata" })} IST
                </summary>
                {Object.entries(p.picks).map(([k, v]) => (
                  <details key={k}>
                    <summary>
                      {k} · {v.length} picks
                    </summary>
                    {v.map((stock) => (
                      <p key={stock}>
                        <b>{stock}</b> {p.why[stock]}
                      </p>
                    ))}
                  </details>
                ))}
              </details>
            ))}
            <p>
              Excluded leaders ·{" "}
              {Object.entries(a.exclusions ?? {})
                .map(([k, v]) => k + " (" + v + ")")
                .join(", ") || "None reported"}
            </p>
            <details>
              <summary>Opening watch · two consecutive scans</summary>
              <p>Observations only. Includes stocks with short history.</p>
              {Object.entries(a.watch ?? {}).map(([sym, why]) => (
                <p key={sym}>
                  {sym} · {why}
                </p>
              ))}
            </details>
            {a.last && (
              <details>
                <summary>Last EOD review · {a.last}</summary>
                {Object.entries(a.review ?? {}).map(([k, v]) => (
                  <p key={k}>
                    {label(Number(k.split(" ")[0]))} {k.slice(k.indexOf(" ") + 1)} · {v.hits}/{v.calls} hits ·
                    net per ten slots {v.net === null ? "—" : pct(v.net, 1)}
                  </p>
                ))}
              </details>
            )}
          </>
        )}
        {study.data ? (
          <Comparison data={study.data} />
        ) : (
          <p>{study.isError ? "Study unavailable" : "Loading study…"}</p>
        )}
      </details>
    </section>
  );
}
