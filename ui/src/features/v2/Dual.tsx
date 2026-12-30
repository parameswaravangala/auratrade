import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { z } from "zod";
import "./phase-five.css";

const n = z.number(),
  s = z.string(),
  b = z.boolean();
const summary = z.object({
  start: s,
  end: s,
  rows: z.array(
    z.object({
      window: s,
      minute: n,
      name: s,
      delay: n,
      days: n,
      active: n,
      calls: n,
      hits: n,
      priced: n,
      net: n.nullable(),
    }),
  ),
});
const live = z.object({
  day: s,
  at: s,
  plans: z.array(
    z.object({
      minute: n,
      at: s,
      picks: z.record(s, z.array(s)),
      depth: n,
      observed: n,
      regime: s,
      promoted: b,
      approved: b,
      metrics: z.record(s, z.object({ leader: n, profit: n, edge: n, acceleration: n, gain: n })),
    }),
  ),
  review: z
    .object({
      day: s,
      total: n,
      results: z.array(
        z.object({
          minute: n,
          missed: z.array(s),
          hits: n,
          edge: n.nullable(),
          promoted: b,
          approved: b,
        }),
      ),
    })
    .nullable(),
});

function useReport<T>(file: string, schema: z.ZodType<T>) {
  return useQuery({
    queryKey: ["dual", file],
    retry: false,
    refetchInterval: file === "live" ? 20000 : 300000,
    queryFn: async ({ signal }) => {
      const res = await fetch("/dual-" + file + ".json", { cache: "no-store", signal });
      if (!res.ok) throw Error("Missing report");
      return schema.parse(await res.json());
    },
  });
}
const clock = (t: number) => (t ? "09:" + String(15 + t) : "Pre-open");
const pct = (v: number | null) => (v === null ? "—" : v.toFixed(2) + "%");
const minutes = Array.from({ length: 31 }, (_, i) => i);

export function Comparison({ data }: { data: z.infer<typeof summary> }) {
  const [minute, setMinute] = useState(5),
    [recent, setRecent] = useState(false);
  const rows = data.rows.filter((r) => r.minute === minute && r.window === (recent ? "Latest 250" : "Full"));
  return (
    <>
      <div className="p5-controls">
        <label>
          Decision time{" "}
          <select
            value={minute}
            onChange={(e) => {
              setMinute(Number(e.target.value));
            }}
          >
            {minutes.map((t) => (
              <option key={t} value={t}>
                {clock(t)}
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
          Latest 250 sessions
        </label>
      </div>
      <p>
        {data.start} – {data.end} · Closing top-ten hits per list selection. Net per priced simulation after
        0.50% costs and a one-minute delay. P6 Exit uses no delay.
      </p>
      <div className="momentum-scroll p5-table">
        <table>
          <thead>
            <tr>
              {["Ranking", "Days", "Active", "Hits / picks", "Precision", "Priced", "Net"].map((v) => (
                <th key={v}>{v}</th>
              ))}
            </tr>
          </thead>
          <tbody>
            {rows.map((r) => (
              <tr key={r.name}>
                <td>{r.name}</td>
                <td>{r.days}</td>
                <td>{r.active}</td>
                <td>
                  {r.hits} / {r.calls}
                </td>
                <td>{pct(r.calls ? (100 * r.hits) / r.calls : null)}</td>
                <td>{r.priced}</td>
                <td>{pct(r.net)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <p>
        Earlier rankings appear at their original times. Raw gain sorts the expanded pool. Historical prices
        approximate fills. The older 500 sessions are reconstructed and lack order books.
      </p>
    </>
  );
}

export function Dual({ backtest, now }: { backtest: boolean; now: number }) {
  const q = useReport("summary", summary),
    paper = useReport("live", live);
  const [at, setAt] = useState(0),
    [arm, setArm] = useState("Leader");
  const a = paper.data,
    plan = at ? a?.plans.find((p) => p.minute === at) : a?.plans.at(-1);
  return (
    <section className="p5">
      <details open={backtest}>
        <summary>
          Closing leaders &amp; profitability ·{" "}
          {backtest ? "750 sessions" : String(a?.plans.length ?? 0) + " / 30 snapshots"}
        </summary>
        <p>
          Leader estimates a top-ten finish. Edge ranks estimated net returns and profit probability. Momentum
          adds acceleration to gain. Champion uses Leader only after it beats Momentum in two consecutive
          30-session blocks. Approved requires positive Edge returns above Momentum in both blocks. Paper
          only.
        </p>
        {!backtest &&
          (!a ? (
            <p>{paper.isError ? "Observer unavailable" : "Loading observer…"}</p>
          ) : (
            <>
              <p>
                {a.day} · {now - Date.parse(a.at) > 90000 ? "Stale update" : a.at.slice(11, 19) + " UTC"} ·{" "}
                {a.plans.length ? "Frozen snapshots" : "No timely snapshots recorded"}
              </p>
              {a.plans.length > 0 && (
                <div className="p5-controls">
                  <label>
                    Snapshot{" "}
                    <select
                      value={at}
                      onChange={(e) => {
                        setAt(Number(e.target.value));
                      }}
                    >
                      <option value={0}>Latest</option>
                      {a.plans.map((p) => (
                        <option key={p.minute} value={p.minute}>
                          {clock(p.minute)}
                        </option>
                      ))}
                    </select>
                  </label>
                  <label>
                    Ranking{" "}
                    <select
                      value={arm}
                      onChange={(e) => {
                        setArm(e.target.value);
                      }}
                    >
                      {["Leader", "Edge", "Momentum", "Champion", "Approved", "Raw gain"].map((v) => (
                        <option key={v}>{v}</option>
                      ))}
                    </select>
                  </label>
                </div>
              )}
              {plan && (
                <>
                  <p>
                    {clock(plan.minute)} IST · {plan.regime} breadth · {plan.observed} observed · {plan.depth}{" "}
                    fresh books across lists · Champion uses {plan.promoted ? "Leader" : "Momentum"} · Edge{" "}
                    {plan.approved ? "approved for paper tracking" : "withheld"}
                  </p>
                  <div className="momentum-scroll p5-table">
                    <table>
                      <thead>
                        <tr>
                          {["Stock", "Top ten", "Profit", "Est. net", "Gain", "Acceleration (pp)"].map(
                            (v) => (
                              <th key={v}>{v}</th>
                            ),
                          )}
                        </tr>
                      </thead>
                      <tbody>
                        {plan.picks[arm]?.map((symbol, i) => {
                          const v = plan.metrics[symbol];
                          return (
                            v && (
                              <tr key={symbol}>
                                <td>
                                  {i + 1}. {symbol}
                                </td>
                                <td>{pct(v.leader * 100)}</td>
                                <td>{pct(v.profit * 100)}</td>
                                <td>{pct(v.edge)}</td>
                                <td>{pct(v.gain)}</td>
                                <td>{v.acceleration.toFixed(2)}</td>
                              </tr>
                            )
                          );
                        })}
                      </tbody>
                    </table>
                  </div>
                </>
              )}
              {a.review && (
                <details>
                  <summary>
                    {a.review.day} · {a.review.results.length}/{a.review.total} checkpoints learned
                  </summary>
                  {a.review.results.map((r) => (
                    <p key={r.minute}>
                      {clock(r.minute)} · Leader {r.hits}/10 · eligible misses {r.missed.join(", ") || "none"}{" "}
                      · Edge {pct(r.edge)} · next {r.promoted ? "Leader" : "Momentum"} ·{" "}
                      {r.approved ? "approved" : "withheld"}
                    </p>
                  ))}
                </details>
              )}
            </>
          ))}
        {backtest &&
          (q.data ? (
            <Comparison data={q.data} />
          ) : (
            <p>{q.isError ? "Comparison unavailable" : "Loading results…"}</p>
          ))}
      </details>
    </section>
  );
}
