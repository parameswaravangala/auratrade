import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { z } from "zod";
import "./phase-five.css";
const n = z.number(),
  s = z.string();
const row = z.object({
  name: s,
  minute: n,
  hits: n,
  calls: n,
  priced: n,
  declines: n,
  net: n,
  lag: n,
  delayed: n,
});
const rows = z.array(row.extend({ days: n, active: n }));
const study = z.object({
  days: n,
  start: s,
  end: s,
  rows,
  recent: rows,
  coverage: z.record(s, n),
  gates: z.record(s, n),
  stress: z
    .record(
      s,
      z.array(
        z.object({
          calls: n,
          near: n,
          flat: n,
          kept: n,
          stressed: n.nullable(),
          base: n.nullable(),
          perDay: n,
          stressDay: n,
        }),
      ),
    )
    .optional(),
});
const reason = z.object({
  factors: z.array(s),
  metrics: z.array(n).nullable(),
  history: n,
  news: n,
  event: n,
  gain: n,
  sector: n.nullable(),
});
const plan = z.object({
  at: s,
  picks: z.record(s, z.array(s)),
  why: z.record(s, reason),
  choice: n.nullable(),
  coverage: z.object({
    pool: n,
    mapped: n,
    short: n,
    position: n.nullable(),
    news: n,
    events: n,
    warnings: z.array(s),
  }),
});
const live = z.object({
  at: s,
  status: s,
  day: s,
  last: s.nullable(),
  plans: z.record(s, plan),
  review: z.record(
    s,
    z.object({
      status: s,
      rows: z.array(row),
      validation: n.optional(),
      nextChoice: n.nullable().optional(),
    }),
  ),
});
const time = (v: number) => (v === 0 ? "Before open" : v === 2 ? "09:17" : v === 5 ? "09:20" : "09:45");
const pct = (v: number, k: number) => (k ? (v / k).toFixed(2) + "%" : "—");
const pp = (v?: number) => (v === undefined ? "—" : pct(100 * v, 1));
function useFeed<T>(file: string, type: z.ZodType<T>) {
  return useQuery({
    queryKey: ["specialists", file],
    retry: false,
    refetchInterval: file === "live" ? 20000 : 300000,
    queryFn: async ({ signal }) => {
      const res = await fetch("/specialists-" + file + ".json", { signal, cache: "no-store" });
      if (!res.ok) throw Error("Missing feed");
      return type.parse(await res.json());
    },
  });
}
export function SpecialistStudy({ data }: { data: z.infer<typeof study> }) {
  const [t, setT] = useState(30),
    [recent, setRecent] = useState(false),
    [all, setAll] = useState(false);
  const items = (recent ? data.recent : data.rows).filter((r) => r.minute === t);
  const selective = items.find((r) => r.name === "S7 Selective");
  const c = data.coverage;
  const stress = data.stress?.[String(t)]?.[recent ? 3 : 0];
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
            {[0, 2, 5, 30].map((k) => (
              <option key={k} value={k}>
                {time(k)}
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
          Latest 250
        </label>
        <label>
          <input
            type="checkbox"
            checked={all}
            onChange={(e) => {
              setAll(e.target.checked);
            }}
          />{" "}
          All rankings
        </label>
      </div>
      <p>
        {recent ? "Latest 250 sessions" : data.start + " – " + data.end} · Selective paper entries on{" "}
        <b>
          {selective?.active ?? 0} of {selective?.days ?? 0} days
        </b>
        . Empty slots stay in cash.{" "}
        {t === 0 ? "Gain becomes available after the open." : "Gain sorts by the move already made."}
      </p>
      {stress && (
        <details open>
          <summary>
            Execution check ·{" "}
            {stress.stressed === null
              ? "Unknown"
              : stress.stressed > 0
                ? "Needs forward validation"
                : "Failed"}{" "}
            · research only
          </summary>
          <p>
            Selective averaged {stress.base === null ? "—" : pct(stress.base, 1)} per priced pick. With
            stricter fills, {stress.kept} of {stress.calls} remained and averaged{" "}
            <strong>{stress.stressed === null ? "—" : pct(stress.stressed, 1)}</strong>. Per session across
            ten slots, {pct(stress.perDay, 1)} became {pct(stress.stressDay, 1)}.
          </p>
          <p>
            One minute later, 0.50% cost and at least ₹5 lakh last-minute turnover. Excludes flat prices and
            moves near common price limits. This sensitivity test cannot establish actual fills.
          </p>
        </details>
      )}
      <div className="momentum-scroll p5-table">
        <table>
          <thead>
            <tr>
              {[
                "Ranking",
                "Days",
                "Hits/day",
                "Hits",
                "Priced / picks",
                "Declined",
                "Net",
                "Delayed net",
              ].map((v) => (
                <th key={v}>{v}</th>
              ))}
            </tr>
          </thead>
          <tbody>
            {items
              .filter(
                (r) =>
                  all ||
                  [
                    "Primary",
                    "Continuation",
                    "Gain",
                    "Signal",
                    "Leadership",
                    "S7 Expanded Gain",
                    "S7 Leader model",
                    "S7 Return model",
                    "S7 Selective",
                    "S7 Signal 1m proxy",
                  ].includes(r.name),
              )
              .sort((a, b) => b.hits / b.days - a.hits / a.days)
              .map((r) => (
                <tr key={r.name}>
                  <th>{r.name}</th>
                  <td>{r.days}</td>
                  <td>{(r.hits / r.days).toFixed(2)}</td>
                  <td>{r.hits}</td>
                  <td>
                    {r.priced} / {r.calls}
                  </td>
                  <td>{pct(100 * r.declines, r.priced)}</td>
                  <td>{pct(r.net, r.priced)}</td>
                  <td>{pct(r.lag, r.delayed)}</td>
                </tr>
              ))}
          </tbody>
        </table>
      </div>
      <p>
        Hits count closing top-ten names. Net per priced pick includes 0.20% assumed round-trip cost. Delay
        uses one minute later, or first minute close before market. Missing prices show —. P6 Exit uses its
        own exit time.
      </p>
      <details>
        <summary>Evidence and learning · full history</summary>
        <p>
          Prior index positions {c.positionDays}/{data.days} days · overnight filings {c.newsDays}/{data.days}{" "}
          days · sector coverage {pct(100 * (c.sectors ?? 0), c.stocks ?? 0)} · short-history observations{" "}
          {c.short}.
        </p>
        <p>
          Eight specialists learn separately from settled outcomes. S7 ranks leaders and remaining returns
          separately. The entry rule compares three thresholds on 40 prior days and checks the winner on 20
          later days. Passed on {data.gates[String(t)] ?? 0} days at this cutoff. No live orders.
        </p>
        <p>
          The first 500 sessions use reconstructed controls. Current sector mappings, survivor bias and
          adjusted prices limit comparability. The one-minute Signal proxy uses bars without live filing flags
          or exact quote times. Auction depth and actual fills are unavailable. Older controls appear only on
          available dates.
        </p>
      </details>
    </>
  );
}
function Frozen({ p }: { p: z.infer<typeof plan> }) {
  const c = p.coverage;
  return (
    <>
      <p>
        {new Date(p.at).toLocaleTimeString("en-IN", { timeZone: "Asia/Kolkata" })} IST · {c.pool} stocks ·{" "}
        {c.mapped} stocks mapped to sectors · {c.short} short histories · {c.news} with news · {c.events}{" "}
        event flags · index contracts {c.position ?? "unknown"}
      </p>
      <p>{c.warnings.join(" · ")}</p>
      {Object.entries(p.picks).map(([k, names]) => (
        <details key={k}>
          <summary>
            {k} · {names.length} {k === "Selective" && !names.length ? "— no paper entry" : ""}
          </summary>
          {names.map((sym) => {
            const v = p.why[sym],
              m = v?.metrics;
            return (
              <p key={sym}>
                <b>{sym}</b> · {v?.factors.join(", ") || "Model score"} · {v?.history} prior closes ·{" "}
                {v?.news} filings · sector move {v?.sector == null ? "unknown" : pct(v.sector, 1)}
                <br />
                {m ? (
                  <>
                    Leader {pp(m[0])} · predicted net {pct(m[1] ?? 0, 1)} · decline {pp(m[2])} · above 1/2/3%
                    at close {pp(m[3])} / {pp(m[4])} / {pp(m[5])} · sampled upside {pct(m[6] ?? 0, 1)} /
                    downside {pct(m[7] ?? 0, 1)} · first sampled +1%{" "}
                    {m[8] ? m[8].toFixed(0) + " min" : "unknown"}
                  </>
                ) : (
                  "Limited evidence"
                )}
              </p>
            );
          })}
        </details>
      ))}
    </>
  );
}
export function Specialists({ backtest, now }: { backtest: boolean; now: number }) {
  const q = useFeed("summary", study),
    l = useFeed("live", live),
    a = l.data;
  const fresh = a && !l.isError && Math.abs(now - Date.parse(a.at)) <= 90000;
  return (
    <section className="p5">
      <details open={backtest}>
        <summary>
          Specialists · {q.data?.days ?? "Pending"} sessions ·{" "}
          {fresh ? a.status : "Live unavailable or stale"}
        </summary>
        {!backtest && a && (
          <>
            <p>
              {a.day} · Paper only · Radar snapshots approximate minute bars. Estimates are historical
              frequencies.
            </p>
            {Object.entries(a.plans).map(([t, p]) => (
              <details key={t}>
                <summary>
                  {time(+t)} · {p.picks.Selective?.length ?? 0} paper entries
                </summary>
                <Frozen p={p} />
              </details>
            ))}
            {a.last && (
              <details>
                <summary>Last review · {a.last}</summary>
                {Object.entries(a.review).map(([t, v]) => (
                  <details key={t}>
                    <summary>
                      {time(+t)} · {v.status} · {v.validation ?? 0}/60 evaluation days
                    </summary>
                    {v.rows.map((r) => (
                      <p key={r.name}>
                        {r.name} · {r.hits}/{r.calls} hits · net {pct(r.net, r.priced)}
                      </p>
                    ))}
                  </details>
                ))}
              </details>
            )}
          </>
        )}
        {q.data ? (
          <SpecialistStudy data={q.data} />
        ) : (
          <p>{q.isError ? "Study unavailable" : "Loading study…"}</p>
        )}
      </details>
    </section>
  );
}
