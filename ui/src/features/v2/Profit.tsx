import { GuardPanel } from "./GuardPanel";
import { GapPanel } from "./GapPanel";
import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { z } from "zod";
import "./phase-five.css";

const n = z.number(),
  s = z.string(),
  b = z.boolean(),
  maybe = n.nullable(),
  interval = z.array(n).nullable();
const gate = z.object({ paired: n, passed: b, certified: b, tests: z.record(s, b), lift: interval });
const group = z.object({ period: s, axis: s, label: s, n, gross: n, net: n });
const fee = z.object({
  period: s,
  name: s,
  brokerage: n,
  exchange: n,
  stt: n,
  ipft: n,
  sebi: n,
  stamp: n,
  gst: n,
  spread: n,
  slippage: n,
  impact: n,
});
const study = z.object({
  start: s,
  end: s,
  split: s,
  screen: gate,
  rows: z.array(
    z.object({
      name: s,
      hold: n,
      window: s,
      days: n,
      complete: n,
      active: n,
      calls: n,
      priced: n,
      hits: n,
      missing: n,
      skipped: n,
      wins: n,
      gross: maybe,
      net: maybe,
      daily: maybe,
      ci: interval,
      factor: maybe,
      drawdown: maybe,
      utilisation: maybe,
      withoutBest: maybe,
    }),
  ),
  groups: z.array(group),
  costs: z.array(fee),
  paired: z.array(z.object({ name: s, hold: n, window: s, days: n, lift: maybe, ci: interval })),
  controls: z.array(
    z.object({ name: s, window: s, minute: n, days: n, calls: n, priced: n, hits: n, net: maybe }),
  ),
});
const live = z.object({
  day: s,
  at: s,
  sessions: n,
  training: n,
  missed: n,
  hits: n,
  calls: n,
  gate,
  plan: z
    .object({
      at: s,
      regime: s,
      hold: maybe,
      top: z.array(s),
      sizes: z.record(s, n),
      expected: z.record(s, n),
    })
    .nullable(),
  books: z.record(s, n),
  review: z
    .object({ day: s, hits: n, selected: z.object({ net: n, partial: n, missing: n, priced: n }) })
    .nullable(),
});
function useFile<T>(file: string, schema: z.ZodType<T>) {
  return useQuery({
    queryKey: ["profit", file],
    refetchInterval: file === "live" ? 20000 : 300000,
    retry: false,
    queryFn: async ({ signal }) => {
      const r = await fetch("/profit-" + file + ".json", { signal, cache: "no-store" });
      if (!r.ok) throw Error("Unavailable");
      return schema.parse(await r.json());
    },
  });
}
const pct = (x: number | null) => (x === null ? "—" : x.toFixed(3) + "%");
const ci = (x: number[] | null) => (x ? x.map(pct).join(" to ") : "—");
const label = (h: number | null) => (h === null ? "Cash" : h === 0 ? "Close" : String(h) + " min");
const heads = (cols: string[]) => (
  <thead>
    <tr>
      {cols.map((k) => (
        <th key={k}>{k}</th>
      ))}
    </tr>
  </thead>
);
function Gate({ v }: { v: z.infer<typeof gate> }) {
  const failed = Object.entries(v.tests)
    .filter(([, ok]) => !ok)
    .map(([k]) => k);
  return (
    <p>
      {v.paired} paired sessions ·{" "}
      {v.passed ? "Paper checks passed" : "Pending or failed · " + failed.join(", ")} · 95% daily advantage
      over Gain {ci(v.lift)}
    </p>
  );
}
export function ProfitStudy({ data }: { data: z.infer<typeof study> }) {
  const [period, setPeriod] = useState("Final 200"),
    [hold, setHold] = useState(0),
    [focus, setFocus] = useState("Selective"),
    [minute, setMinute] = useState(5);
  const rows = data.rows.filter((v) => v.window === period && (v.hold === hold || v.hold === -1));
  const pairs = data.paired.filter((v) => v.window === period && v.name === focus);
  const fees = data.costs.filter((v) => v.name === focus);
  const groups = data.groups
    .filter((v) => v.axis !== "Sector" || v.n >= 40)
    .sort((a, b) => a.axis.localeCompare(b.axis) || a.label.localeCompare(b.label));
  return (
    <>
      <p>
        {data.start} – {data.end} · Final 200 from {data.split}. Decisions at 09:20 IST, delayed entry at
        09:21. ₹1 lakh fixed daily capital. Morning lists keep their pre-open picks and use the same delayed
        entry. The regime policy uses its own exit or cash.
      </p>
      <div className="p5-controls">
        <label>
          Period{" "}
          <select
            value={period}
            onChange={(e) => {
              setPeriod(e.target.value);
            }}
          >
            {["Final 200", "First 800", "Full"].map((v) => (
              <option key={v}>{v}</option>
            ))}
          </select>
        </label>
        <label>
          Hold{" "}
          <select
            value={hold}
            onChange={(e) => {
              setHold(Number(e.target.value));
            }}
          >
            {[0, 5, 15, 30, 60, 120].map((v) => (
              <option value={v} key={v}>
                {label(v)}
              </option>
            ))}
          </select>
        </label>
      </div>
      <div className="momentum-scroll p5-table">
        <table>
          {heads([
            "09:20 model",
            "Net",
            "Daily",
            "95% daily range",
            "Complete / days",
            "Active",
            "Hits / picks",
            "Priced",
            "Unknown",
            "Cash skips",
            "Gross",
            "Profit factor",
            "Drawdown",
            "Capital used",
            "Daily ex best 5",
          ])}
          <tbody>
            {rows.map((r) => (
              <tr key={r.name}>
                <td>{r.name}</td>
                <td>{pct(r.net)}</td>
                <td>{pct(r.daily)}</td>
                <td>{ci(r.ci)}</td>
                <td>
                  {r.complete} / {r.days}
                </td>
                <td>{r.active}</td>
                <td>
                  {r.hits} / {r.calls}
                </td>
                <td>{r.priced}</td>
                <td>{r.missing}</td>
                <td>{r.skipped}</td>
                <td>{pct(r.gross)}</td>
                <td>{r.factor?.toFixed(2) ?? "—"}</td>
                <td>{pct(r.drawdown)}</td>
                <td>{pct(r.utilisation)}</td>
                <td>{pct(r.withoutBest)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <p>
        Net uses priced capital. Drawdown compounds daily returns on complete days including cash. Unknown
        exits can bias results. The 30, 60 and 120 minute series end early. Roll and Filter refit every 20
        days using up to the stated history. Filter requires expected gross above 0.50%.
      </p>
      <details>
        <summary>Matched exits and close costs</summary>
        <div className="p5-controls">
          <label>
            Compare{" "}
            <select
              value={focus}
              onChange={(e) => {
                setFocus(e.target.value);
              }}
            >
              {["Selective", "Gain", "Filter 60", "Risk sized"].map((v) => (
                <option key={v}>{v}</option>
              ))}
            </select>
          </label>
        </div>
        <p>Daily portfolio change versus holding the same positions to close on fully priced active days.</p>
        {!pairs.length && <p>Choose Full or Final 200 for paired exit comparisons.</p>}
        {pairs.map((v) => (
          <p key={v.hold}>
            {label(v.hold)} · {v.days} days · {pct(v.lift)} · 95% range {ci(v.ci)}
          </p>
        ))}
        {fees.map((v) => (
          <p key={v.period}>
            {v.period} close · brokerage {pct(v.brokerage)} · taxes and levies{" "}
            {pct(v.exchange + v.stt + v.ipft + v.sebi + v.stamp + v.gst)} · spread {pct(v.spread)} · slippage{" "}
            {pct(v.slippage)} · impact {pct(v.impact)}
          </p>
        ))}
        <p>
          Fixed Upstox intraday fee scenario. Spread, slippage and impact are estimates. Historical books and
          broker fills are unavailable.
        </p>
      </details>
      <details>
        <summary>Why Selective changed · close</summary>
        <p>Overlapping breakdowns. Sectors with fewer than 40 priced observations are hidden.</p>
        <div className="momentum-scroll p5-table">
          <table>
            {heads(["Group", "Bucket", "Period", "Priced", "Gross", "Net"])}
            <tbody>
              {groups.map((v) => (
                <tr key={v.axis + v.label + v.period}>
                  <td>{v.axis}</td>
                  <td>{v.label}</td>
                  <td>{v.period}</td>
                  <td>{v.n}</td>
                  <td>{pct(v.gross)}</td>
                  <td>{pct(v.net)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </details>
      <details>
        <summary>All rankings · original 50 bp comparisons</summary>
        <p>
          Earlier studies retain their own decision time, exits and sample size. Original net per priced pick
          uses 0.50% fixed costs.
        </p>
        <div className="p5-controls">
          <label>
            Cutoff{" "}
            <select
              value={minute}
              onChange={(e) => {
                setMinute(Number(e.target.value));
              }}
            >
              {Array.from({ length: 31 }, (_, v) => (
                <option value={v} key={v}>
                  {v ? "09:" + String(15 + v) : "Pre-open"}
                </option>
              ))}
            </select>
          </label>
        </div>
        <div className="momentum-scroll p5-table">
          <table>
            {heads(["Ranking", "Period", "Days", "Hits / picks", "Priced", "Net"])}
            <tbody>
              {data.controls
                .filter((v) => v.minute === minute)
                .map((v) => (
                  <tr key={v.name + v.window}>
                    <td>{v.name}</td>
                    <td>{v.window}</td>
                    <td>{v.days}</td>
                    <td>
                      {v.hits} / {v.calls}
                    </td>
                    <td>{v.priced}</td>
                    <td>{pct(v.net)}</td>
                  </tr>
                ))}
            </tbody>
          </table>
        </div>
      </details>
      <details>
        <summary>Historical checks · final 200</summary>
        <Gate v={data.screen} />
        <p>
          Historical checks cannot certify real execution. Forward evaluation requires 83 paired sessions, 60
          active, 95% coverage, positive lower bounds on daily net and advantage over Gain, profit factor
          above 1.2, drawdown under 10% and positive returns excluding the five best days.
        </p>
      </details>
    </>
  );
}

export function Profit({ backtest, now }: { backtest: boolean; now: number }) {
  const q = useFile("summary", study),
    l = useFile("live", live),
    a = l.data;
  return (
    <section className="p5">
      <GuardPanel backtest={backtest} now={now} />
      <GapPanel backtest={backtest} now={now} />
      {backtest && <HorizonPanel />}
      <details open={backtest}>
        <summary>Profitability · {backtest ? "1,000 sessions" : "forward paper evidence"}</summary>
        {backtest ? (
          q.data ? (
            <ProfitStudy data={q.data} />
          ) : (
            <p>{q.isError ? "Study unavailable" : "Loading…"}</p>
          )
        ) : !a ? (
          <p>{l.isError ? "Observer unavailable" : "Loading…"}</p>
        ) : (
          <>
            <p>
              {a.day} ·{" "}
              {Math.abs(now - Date.parse(a.at)) > 90000 ? "Stale update" : a.at.slice(11, 19) + " UTC"} ·{" "}
              {a.sessions} reviews · {a.training} training days ·{" "}
              {a.gate.certified ? "Forward checks passed" : "Uncertified"} · paper only
            </p>
            <p>
              Closing leader precision {a.calls ? pct((100 * a.hits) / a.calls) : "—"} · {a.hits} hits /{" "}
              {a.calls} top-ten slots · {a.missed} missed sessions · research target 99%
            </p>
            <Gate v={a.gate} />
            {a.plan ? (
              <>
                <p>
                  {a.plan.regime} breadth · {label(a.plan.hold)} · {Object.keys(a.books).length} quote windows
                </p>
                {a.plan.top.map((s) => (
                  <p key={s}>
                    {s} · expected gross {pct(a.plan?.expected[s] ?? null)} · paper allocation ₹
                    {a.plan?.hold === null ? 0 : (a.plan?.sizes[s] ?? 0)}
                  </p>
                ))}
              </>
            ) : (
              <p>No timely 09:20 plan recorded.</p>
            )}
            {a.review && (
              <p>
                {a.review.day} · {a.review.hits}/10 leaders · {a.review.selected.priced} priced ·{" "}
                {a.review.selected.partial} partial · {a.review.selected.missing} unknown ·{" "}
                {a.review.selected.missing ? "Incomplete" : "Paper net ₹" + a.review.selected.net.toFixed(2)}
              </p>
            )}
            <p>
              Simulated depth fills only. The live close proxy is 15:19 IST. This forward check is separate
              from the existing 83-session job.
            </p>
          </>
        )}
      </details>
    </section>
  );
}

const horizonRows = z.array(
  z.object({
    name: s,
    calls: n,
    hits: n,
    active: n,
    priced: n,
    missing: n,
    net: maybe,
    daily: maybe,
    ci: interval,
  }),
);
const horizon = z.object({ start: s, end: s, rows: horizonRows, walk: horizonRows, blocks: z.array(s) });
const paired = z.object({
  start: s,
  end: s,
  matched: n,
  changed: n,
  timed: maybe,
  close: maybe,
  excluded: n,
  excludedClose: maybe,
  missingClose: n,
  consensusCalls: n,
  consensusDays: n,
  consensusMissing: n,
  consensusNet: maybe,
});
export function PairedExits({ report: r }: { report: z.infer<typeof paired> }) {
  return (
    <details open>
      <summary>Exit timing · frozen 200 sessions</summary>
      <p>
        {r.matched} comparable trades · {r.changed} changed exit time · Adaptive {pct(r.timed)} vs close{" "}
        {pct(r.close)}
      </p>
      {!r.changed && (
        <p>
          <strong>No priced trade tested a different exit.</strong>
        </p>
      )}
      <p>
        {r.excluded} trades lacked a timed price. Their close return was {pct(r.excludedClose)}. This does not
        estimate the missing exits. {r.missingClose} missing close comparisons.
      </p>
      <p>
        Experimental three-horizon entry filter · {r.consensusCalls} calls over {r.consensusDays} active days
        ·{" "}
        {r.consensusCalls
          ? pct(r.consensusNet) + " on priced trades · " + String(r.consensusMissing) + " missing"
          : "No evidence of profitability"}
      </p>
    </details>
  );
}
function HorizonPanel() {
  const check = useFile("paired", paired);
  const q = useFile("horizon", horizon);
  return (
    <details>
      <summary>09:20 discovery and exits · paper research</summary>
      {q.data &&
        (check.data && check.data.start === q.data.start && check.data.end === q.data.end ? (
          <PairedExits report={check.data} />
        ) : (
          <p>Matched exit verification unavailable for this period.</p>
        ))}
      {q.data ? <HorizonStudy data={q.data} /> : <p>{q.isError ? "Replay unavailable" : "Loading…"}</p>}
    </details>
  );
}
export function HorizonStudy({ data }: { data: z.infer<typeof horizon> }) {
  const [walk, setWalk] = useState(false);
  const [all, setAll] = useState(false);
  const rows = walk ? data.walk : data.rows;
  return (
    <>
      <p>
        <strong>Adaptive exits blocked</strong> · Final 200 · {data.blocks.join(" · ")}
      </p>
      <label>
        Replay period{" "}
        <select
          value={walk ? "walk" : "final"}
          onChange={(e) => {
            setWalk(e.target.value === "walk");
          }}
        >
          <option value="final">
            Frozen 200 · {data.start} to {data.end}
          </option>
          <option value="walk">Earlier 600 · refit every 50 sessions</option>
        </select>
      </label>
      <label>
        <input
          type="checkbox"
          checked={all}
          onChange={(e) => {
            setAll(e.target.checked);
          }}
        />
        All rankings
      </label>
      <div style={{ overflowX: "auto", maxHeight: "45vh" }}>
        <table>
          {heads([
            "Model",
            "Leaders / calls",
            "Active days¹",
            "Priced",
            "Missing",
            "Net on priced",
            "Daily 95% range¹",
          ])}
          <tbody>
            {rows
              .filter(
                (r) =>
                  all ||
                  [
                    "Discovery",
                    "Before breakout",
                    "Ungated",
                    "Gated close",
                    "Adaptive",
                    "Common exits",
                    "Gain",
                    "CatBoost",
                  ].includes(r.name),
              )
              .map((r) => (
                <tr key={r.name}>
                  <td>{r.name}</td>
                  <td>
                    {r.hits}/{r.calls}
                  </td>
                  <td>{r.active}</td>
                  <td>{r.priced}</td>
                  <td>{r.missing}</td>
                  <td>
                    {pct(r.net)}
                    {r.missing > 0 ? " partial" : ""}
                  </td>
                  <td>{ci(r.ci)}</td>
                </tr>
              ))}
          </tbody>
        </table>
      </div>
      <p>
        ¹ Only complete sessions count. The interval estimates mean daily return on ₹100,000 including idle
        days. Missing prices can bias results.
      </p>
      <details>
        <summary>How to read the replay</summary>
        <p>
          200 training sessions precede the 800 scored sessions. These historical dates have been studied
          before. Leader hits count closing top-ten stocks, regardless of trade outcome.
        </p>
        <p>
          Before breakout limits opening moves to under 2% in either direction. Gated close, Adaptive and
          Common exits use the same entries. Adaptive chooses 5, 15, 30, 60 minutes or close at entry. Common
          exits excludes 30 and 60 minutes because some archives lack those prices. This comparison was added
          after inspecting coverage.
        </p>
      </details>
    </>
  );
}
