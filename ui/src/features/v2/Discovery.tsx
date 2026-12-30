import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { z } from "zod";
import "./phase-five.css";

const n = z.number(),
  s = z.string(),
  ci = z.array(n).nullable();
const summary = z.object({
  start: s,
  end: s,
  frozen: s,
  through: s,
  last: s,
  recent: n,
  events: n,
  approved: z.array(n),
  review: z.record(s, n),
  rows: z.array(
    z.object({
      minute: n,
      name: s,
      window: s,
      days: n,
      active: n,
      hits: n,
      calls: n,
      priced: n,
      gross: n,
      wins: n.nullable(),
      netCI: ci,
      hitCI: ci,
      complete: n,
    }),
  ),
});
const live = z.object({
  day: s,
  at: s,
  plans: z.array(
    z.object({
      minute: n,
      passed: z.boolean(),
      at: s,
      picks: z.record(s, z.array(s)),
      metrics: z.record(s, z.object({ net: n, event: n, novelty: n, compression: n, pressure: n, peer: n })),
    }),
  ),
  flow: z
    .object({
      at: s,
      count: n,
      confirmed: z.array(s),
      signals: z.record(
        s,
        z.object({
          pressure: n,
          bidChange: n,
          impact: n,
          spread: n,
          replenishment: n.nullable(),
        }),
      ),
    })
    .nullable(),
  review: z
    .object({
      day: s,
      results: z.array(
        z.object({
          minute: n,
          name: s,
          hits: n,
          priced: n,
          net: n.nullable(),
          losses: z.array(s),
          misses: z.array(s),
        }),
      ),
    })
    .nullable(),
});
function useReport<T>(file: string, schema: z.ZodType<T>) {
  return useQuery({
    queryKey: ["discovery", file],
    retry: false,
    refetchInterval: file === "live" ? 20000 : 300000,
    queryFn: async ({ signal }) => {
      const response = await fetch("/discovery-" + file + ".json", { cache: "no-store", signal });
      if (!response.ok) throw Error("Unavailable");
      return schema.parse(await response.json());
    },
  });
}
const fmt = (v: number | null) => (v === null ? "—" : v.toFixed(3) + "%");
const time = (t: number) => (t ? "09:" + String(15 + t) : "Pre-open");
const interval = (v: number[] | null) => (v ? v.map((a) => a.toFixed(2)).join(" to ") : "—");
export function DiscoveryStudy({ data }: { data: z.infer<typeof summary> }) {
  const [period, setPeriod] = useState("Full"),
    [t, setT] = useState(5),
    [cost, setCost] = useState(50);
  const slots = period === "Recent open" ? [0] : period === "Shared 750" ? [0, 2, 5, 30] : [0, 5];
  const minute = slots.includes(t) ? t : (slots[0] ?? 0);
  const rows = data.rows.filter((v) => v.window === period && v.minute === minute);
  const title =
    period === "Recent open"
      ? "Daily opens after " + data.end + " through " + data.last
      : period === "Frozen 200"
        ? "Fixed models from " + data.frozen + " through " + data.end
        : period === "Shared 750"
          ? "Existing replay through " + data.end
          : data.start + " – " + data.end;
  return (
    <>
      <div className="p5-controls">
        <label>
          Evaluation{" "}
          <select
            value={period}
            onChange={(e) => {
              setPeriod(e.target.value);
            }}
          >
            <option value="Full">1,000 sessions</option>
            <option value="Frozen 200">Frozen final 200</option>
            <option value="Shared 750">All rankings · shared 750</option>
            <option value="Recent open">Recent daily · {data.recent}</option>
          </select>
        </label>
        <label>
          Cutoff{" "}
          <select
            value={minute}
            onChange={(e) => {
              setT(Number(e.target.value));
            }}
          >
            {slots.map((v) => (
              <option key={v} value={v}>
                {time(v)}
              </option>
            ))}
          </select>
        </label>
        <label>
          Round-trip costs{" "}
          <select
            value={cost}
            onChange={(e) => {
              setCost(Number(e.target.value));
            }}
          >
            {[20, 35, 50].map((v) => (
              <option value={v} key={v}>
                {v} bp
              </option>
            ))}
          </select>
        </label>
      </div>
      <p>
        {title} ·{" "}
        {period === "Recent open"
          ? "Open-to-close proxy only. No intraday fills."
          : "One-minute entry delay. P6 Exit uses its original zero delay."}{" "}
        Gross is the break-even cost per priced pick. Negative gross loses even before costs.
      </p>
      <div className="momentum-scroll p5-table">
        <table>
          <thead>
            <tr>
              {[
                "Ranking",
                "Days",
                "Active",
                "Hits / picks",
                "Priced",
                "Gross",
                "Net",
                "Net wins",
                "95% hit lift",
                "95% net at 50 bp",
              ].map((v) => (
                <th key={v}>{v}</th>
              ))}
            </tr>
          </thead>
          <tbody>
            {rows.map((v) => {
              const gross = v.priced ? v.gross / v.priced : null;
              return (
                <tr key={v.name}>
                  <td>{v.name}</td>
                  <td>{v.days}</td>
                  <td>{v.active}</td>
                  <td>
                    {v.hits} / {v.calls}
                  </td>
                  <td>{v.priced}</td>
                  <td>{fmt(gross)}</td>
                  <td>{fmt(gross === null ? null : gross - cost / 100)}</td>
                  <td>{cost === 50 && v.wins !== null && v.priced ? fmt((100 * v.wins) / v.priced) : "—"}</td>
                  <td>{interval(v.hitCI)}</td>
                  <td>{interval(v.netCI)}</td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
      <details>
        <summary>Validation and rejected picks</summary>
        <p>
          Final models trained through {data.through}.{" "}
          {data.approved.length
            ? "Passed historical paper screen at " + data.approved.map(time).join(", ")
            : "No cutoff passed the paper profit screen."}{" "}
          Live orders are disabled.
        </p>
        <p>
          Intervals use ten-session blocks. Hit lift counts additional closing leaders per day against Gain at
          09:20 or prior gain before open. Net intervals use ten equal slots, unfilled selection slots in cash
          and only fully priced days. Costs remain fixed at 50 bp for intervals and selection.
        </p>
        <p>
          LightGBM, CatBoost and LambdaRank predict leaders. Blend combines their ranks. Return estimates
          gross upside. Selective requires estimated upside above 0.50%. No catalyst, No peers and No setup
          remove inputs from Return one group at a time.
        </p>
        <p>
          Overnight filings observed on {data.events}/1,000 days. Counts across both decisions include
          repeated stocks.{" "}
          {Object.entries(data.review)
            .map(([k, v]) => k + " " + v.toLocaleString())
            .join(" · ")}
        </p>
        <p>
          Archived lists retain their original coverage and eligibility. The final 200 sessions overlap
          previously studied history. Historical depth was unavailable. Earlier prices are reconstructed and
          sector mappings are static.
        </p>
      </details>
    </>
  );
}
export function Discovery({ backtest, now }: { backtest: boolean; now: number }) {
  const q = useReport("summary", summary),
    p = useReport("live", live);
  const a = p.data;
  const [rank, setRank] = useState("Return");
  return (
    <section className="p5">
      <details open={backtest}>
        <summary>
          Discovery · {backtest ? "1,000 sessions and costs" : "paper forecasts and order flow"}
        </summary>
        {backtest ? (
          q.data ? (
            <DiscoveryStudy data={q.data} />
          ) : (
            <p>{q.isError ? "Results unavailable" : "Loading results…"}</p>
          )
        ) : !a ? (
          <p>{p.isError ? "Observer unavailable" : "Loading observer…"}</p>
        ) : (
          <>
            <p>
              {a.day} ·{" "}
              {Math.abs(now - Date.parse(a.at)) > 90000 ? "Stale update" : a.at.slice(11, 19) + " UTC"} ·{" "}
              {a.plans.length ? "Frozen paper snapshots" : "No timely predictions recorded"}
            </p>
            {a.plans.length > 0 && (
              <div className="p5-controls">
                <label>
                  Model{" "}
                  <select
                    value={rank}
                    onChange={(e) => {
                      setRank(e.target.value);
                    }}
                  >
                    {["Return", "Selective", "Blend", "LightGBM", "CatBoost", "LambdaRank"].map((v) => (
                      <option key={v}>{v}</option>
                    ))}
                  </select>
                </label>
              </div>
            )}
            {a.plans.map((plan) => (
              <details key={plan.minute}>
                <summary>
                  {time(plan.minute)} · {plan.at.slice(11, 19)} UTC ·{" "}
                  {plan.passed ? "Paper screen passed" : "Research only"}
                </summary>
                {plan.picks[rank]?.map((symbol) => {
                  const v = plan.metrics[symbol];
                  return (
                    v && (
                      <p key={symbol}>
                        {symbol} · estimated net {fmt(v.net)} · catalyst {v.event} · novelty{" "}
                        {v.novelty.toFixed(2)} · compression {v.compression.toFixed(2)} · accumulation{" "}
                        {v.pressure.toFixed(2)} · peer move {fmt(v.peer)}
                      </p>
                    )
                  );
                })}
              </details>
            ))}
            {a.flow && (
              <details>
                <summary>
                  {a.flow.at.slice(11, 19)} UTC · {a.flow.count} fresh books · {a.flow.confirmed.length}{" "}
                  confirmations
                </summary>
                {Object.entries(a.flow.signals).map(([symbol, v]) => (
                  <p key={symbol}>
                    {symbol} · imbalance {v.pressure.toFixed(2)} · bid move {fmt(v.bidChange)} · same-price
                    size change {v.replenishment ?? "unknown"} · impact {fmt(v.impact)}
                  </p>
                ))}
              </details>
            )}
            {a.review && (
              <details>
                <summary>Close review · {a.review.day}</summary>
                {a.review.results.map((v) => (
                  <p key={String(v.minute) + v.name}>
                    {time(v.minute)} · {v.name} · {v.hits} hits · {v.priced} priced · net {fmt(v.net)} ·
                    losses {v.losses.join(", ") || "none"} · missed {v.misses.join(", ") || "none"}
                  </p>
                ))}
              </details>
            )}
          </>
        )}
      </details>
    </section>
  );
}
