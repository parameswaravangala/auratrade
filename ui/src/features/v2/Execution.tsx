import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { z } from "zod";
import "./phase-five.css";
const n = z.number(),
  s = z.string();
const study = z.object({
  days: n,
  start: s,
  end: s,
  passed: z.boolean(),
  history: n,
  attr: z.array(z.object({ name: s, count: n, net: n.nullable() })),
  rows: z.array(
    z.object({
      window: s,
      name: s,
      minute: n,
      delay: n,
      days: n,
      active: n,
      calls: n,
      priced: n,
      hits: n,
      pricedHits: n.nullable(),
      gross: n,
      declines: n,
      exits: n,
    }),
  ),
});
const paper = z.object({
  day: s,
  at: s,
  status: s,
  last: s.nullable(),
  report: z
    .object({
      regime: s,
      checkedAt: s,
      validated: z.boolean(),
      observed: n,
      passable: n,
      selective: z.record(s, s),
      quality: z.record(
        s,
        z.object({ reason: s, spread: n.optional(), impact: n.optional(), imbalance: n.optional() }),
      ),
      positions: z.record(
        s,
        z.object({ mode: n, edge: n, probability: n, status: s, trailing: z.boolean() }),
      ),
    })
    .nullable(),
  review: z
    .object({
      learned: z.boolean(),
      tracked: n,
      unknown: n,
      net: n.nullable(),
      sessions: n,
      validated: z.boolean(),
    })
    .nullable(),
});
function useFile<T>(file: string, schema: z.ZodType<T>) {
  return useQuery({
    queryKey: ["execution", file],
    retry: false,
    refetchInterval: file === "live" ? 20000 : 300000,
    queryFn: async ({ signal }) => {
      const res = await fetch("/execution-" + file + ".json", { cache: "no-store", signal });
      if (!res.ok) throw Error("Unavailable");
      return schema.parse(await res.json());
    },
  });
}
const pct = (x: number | null) => (x === null ? "—" : x.toFixed(2) + "%");
const label = (t: number) => (t === 0 ? "Pre-open" : t === 2 ? "09:17" : t === 5 ? "09:20" : "09:45");
const focus = [
  "Gain",
  "S7 Expanded Gain",
  "S7 Selective",
  "Selective Immediate",
  "Selective Immediate held",
  "Selective Immediate adaptive",
  "Selective Pullback",
  "Selective Breakout",
  "Learned shortlist",
  "Validated",
  "Gain screened",
  "Primary",
  "Signal",
];
export function ExecutionStudy({ data }: { data: z.infer<typeof study> }) {
  const [minute, setMinute] = useState(5),
    [cost, setCost] = useState(50),
    [delay, setDelay] = useState(1),
    [period, setPeriod] = useState("Full"),
    [all, setAll] = useState(false);
  const window = minute === 5 ? period : ["Full", "Latest 250"].includes(period) ? period : "Full";
  const list = data.rows.filter(
    (r) => r.minute === minute && r.window === window && r.delay === delay && (all || focus.includes(r.name)),
  );
  return (
    <>
      <div className="p5-controls">
        <label>
          Decision{" "}
          <select
            value={minute}
            onChange={(e) => {
              setMinute(Number(e.target.value));
            }}
          >
            {[5, 0, 2, 30].map((t) => (
              <option value={t} key={t}>
                {label(t)}
              </option>
            ))}
          </select>
        </label>
        <label>
          Delay{" "}
          <select
            value={delay}
            onChange={(e) => {
              setDelay(Number(e.target.value));
            }}
          >
            {[0, 1, 3, 5].map((t) => (
              <option value={t} key={t}>
                {t} min
              </option>
            ))}
          </select>
        </label>
        <label>
          Cost{" "}
          <select
            value={cost}
            onChange={(e) => {
              setCost(Number(e.target.value));
            }}
          >
            {[20, 35, 50].map((t) => (
              <option value={t} key={t}>
                {t} bp
              </option>
            ))}
          </select>
        </label>
        <label>
          Sample{" "}
          <select
            value={window}
            onChange={(e) => {
              setPeriod(e.target.value);
            }}
          >
            {(minute === 5 ? ["Full", "Latest 250", "Weak", "Mixed", "Strong"] : ["Full", "Latest 250"]).map(
              (v) => (
                <option key={v}>{v}</option>
              ),
            )}
          </select>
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
        {data.start} – {data.end} · Historical price proxies only. Net is per priced pick after round-trip
        costs. Hits count shortlisted closing leaders. Priced hits require entry and exit prices.
      </p>
      {minute === 30 && delay === 3 && (
        <p role="alert">
          09:48 prices are missing for most sessions. This sample is too small for comparison.
        </p>
      )}
      {minute === 5 && (
        <p>
          Only two sessions produced priced picks under the validation rule at a one-minute delay across the
          full study. Treat this as a small sample.
        </p>
      )}
      <div className="momentum-scroll p5-table">
        <table>
          <thead>
            <tr>
              {[
                "Ranking",
                "Days",
                "Active",
                "Priced / picks",
                "Hits",
                "Priced hits",
                "Net",
                "Declines",
                "Early exits",
              ].map((v) => (
                <th key={v}>{v}</th>
              ))}
            </tr>
          </thead>
          <tbody>
            {list.map((r) => (
              <tr key={r.name}>
                <th>{r.name}</th>
                <td>{r.days}</td>
                <td>{r.active}</td>
                <td>
                  {r.priced} / {r.calls}
                </td>
                <td>{r.hits}</td>
                <td>{r.pricedHits ?? "—"}</td>
                <td>{pct(r.priced ? r.gross / r.priced - cost / 100 : null)}</td>
                <td>{pct(r.priced ? (r.declines * 100) / r.priced : null)}</td>
                <td>{r.exits}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <details>
        <summary>Why 09:20 returns changed · full sample</summary>
        <p>
          Starting with S7 Selective, each row adds one assumption. Delay is one minute. Cost rises from 20 to
          50 bp. Filters exclude near-band, flat and low-turnover stocks in order.
        </p>
        {data.attr.map((r) => (
          <p key={r.name}>
            {r.name} · {r.count} priced · {pct(r.net)}
          </p>
        ))}
      </details>
      <details>
        <summary>Entry, exit and rejection rules</summary>
        <p>
          Immediate, pullback and breakout use the same 09:20 shortlist. The latter two wait up to five
          minutes for confirmation. Delay starts at the trigger. Screened variants check price movement,
          turnover and proximity to common price bands again at entry. Controls keep their original selection
          rules.
        </p>
        <p>
          Held uses the close. Adaptive uses prior paired results by market breadth to choose whether to
          trail. Validated requires positive results at all three delays in separate 40-day and 20-day windows
          at 50 bp. Empty means no entry. Earlier control histories vary. P6 Exit is available at original
          timing only.
        </p>
        <p>
          Live confirmation requires fresh two-sided depth. Historical spread, queues and actual circuit
          limits were unavailable. The older 500 sessions use reconstructed controls.
        </p>
      </details>
    </>
  );
}
export function Execution({ backtest, now }: { backtest: boolean; now: number }) {
  const q = useFile("summary", study),
    l = useFile("live", paper),
    a = l.data,
    p = a?.report;
  return (
    <section className="p5">
      <details open={backtest}>
        <summary>
          09:20 execution · {q.data?.days ?? "Pending"} sessions ·{" "}
          {backtest
            ? q.data?.passed
              ? "Paper validation passed"
              : "No validated entry rule"
            : a && !l.isError && Math.abs(now - Date.parse(a.at)) < 90000
              ? a.status
              : "Live unavailable or stale"}
        </summary>
        {!backtest && p && (
          <>
            <p>
              {a.day} · {p.regime} breadth · {p.passable}/{p.observed} passed price and liquidity checks ·{" "}
              {p.validated ? "Paper validation passed" : "Validation blocked"}
            </p>
            <details>
              <summary>
                Depth and exclusions ·{" "}
                {new Date(p.checkedAt).toLocaleTimeString("en-IN", { timeZone: "Asia/Kolkata" })} IST
              </summary>
              {Object.entries(p.quality).map(([sym, v]) => (
                <p key={sym}>
                  {sym} · {p.selective[sym] ?? "Model shortlist"} · {v.reason}
                  {v.spread !== undefined && (
                    <>
                      {" "}
                      · spread {pct(v.spread)} · impact {pct(v.impact ?? null)} · imbalance{" "}
                      {v.imbalance?.toFixed(2)}
                    </>
                  )}
                </p>
              ))}
            </details>
            {Object.entries(p.positions).map(([sym, v]) => (
              <p key={sym}>
                {sym} · {["Immediate", "Pullback", "Breakout"][v.mode]} · {v.trailing ? "Trailing" : "Hold"} ·
                estimated tradability {pct(v.probability * 100)} · {v.status}
              </p>
            ))}
          </>
        )}
        {!backtest && a?.review && (
          <p>
            Review {a.last} · {a.review.learned ? "Updated" : "Incomplete"} · {a.review.tracked} priced ·{" "}
            {a.review.unknown} unknown · net {pct(a.review.net)} · {a.review.sessions}/60 validation sessions
          </p>
        )}
        {q.data ? (
          <ExecutionStudy data={q.data} />
        ) : (
          <p>{q.isError ? "Study unavailable" : "Loading comparison…"}</p>
        )}
      </details>
    </section>
  );
}
