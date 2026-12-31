import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { z } from "zod";

const n = z.number(),
  s = z.string();
const result = z.object({
  name: s,
  days: n,
  active: n,
  trades: n,
  wins: n,
  net: n,
  stress: n,
  accuracy: n.nullable(),
  drawdown: n,
  buy: n,
});
const extra = z.object({
  symbols: z.array(s).optional(),
  slot: s.optional(),
  day: s,
  net: n,
  wins: n,
  calls: n,
});
const study = z.object({
  start: s,
  end: s,
  ordinary: n,
  idle: n,
  tape: n.optional(),
  ready: n.optional(),
  screened: n.optional(),
  removed: z.array(s).length(3),
  added: z.record(s, z.array(extra)),
  windows: z.record(s, z.array(result)),
});
const money = (v: number) => "₹" + v.toLocaleString("en-IN", { maximumFractionDigits: 2 });
const prior = "Pooled market context";
export function OrdinaryResults({ data }: { data: z.infer<typeof study> }) {
  const [period, setPeriod] = useState("Fixed exclusions");
  const rows = data.windows[period] ?? [];
  const base = rows.find((r) => r.name === prior);
  const combined = "09:25 then 09:35";
  const focus = rows.find((r) => r.name === combined);
  const [show, setShow] = useState(false);
  const visible = show
    ? rows
    : rows.filter(
        (r) =>
          !(r.name in data.added) ||
          r.name === combined ||
          (r.name.endsWith(" interactions") && r.name.startsWith("09:")),
      );
  if (!base) return <p>Control unavailable</p>;
  return (
    <>
      <p>
        {data.start} – {data.end} · 1,000 sessions · {data.ordinary} ordinary days after exclusions ·{" "}
        {data.idle} without prior positions
      </p>
      {focus && (
        <p role="status">
          <strong>
            09:25 then 09:35 · {focus.wins - base.wins} additional wins in {focus.trades - base.trades} extra
            fills · {money(focus.net - base.net)} added
          </strong>{" "}
          · Combined net {money(focus.net)} · {money(focus.stress)} with another 20 bp of costs.
        </p>
      )}
      {data.tape != null && (
        <p>
          Full replay · later prices available on {data.tape} dates. Models ready on {data.ready}. After
          exclusions, {data.screened} idle ordinary days could be screened. Other dates keep the earlier
          decisions. Small sample · forward testing required.
        </p>
      )}
      <label>
        Ordinary-day study{" "}
        <select
          value={period}
          onChange={(e) => {
            setPeriod(e.target.value);
          }}
        >
          {Object.keys(data.windows).map((k) => (
            <option key={k}>{k}</option>
          ))}
        </select>
      </label>
      <p>
        {base.days} dates ·{" "}
        {period === "All sessions"
          ? "No exclusions"
          : "Same dates removed for all models · " + data.removed.join(", ")}
      </p>
      <div className="p5-table" style={{ overflow: "auto" }}>
        <table>
          <thead>
            <tr>
              {[
                "Portfolio",
                "Wins / fills",
                "Win rate",
                "Net",
                "Extra wins",
                "Extra net",
                "With +20 bp",
                "Active days",
                "Drawdown",
              ].map((h) => (
                <th key={h}>{h}</th>
              ))}
            </tr>
          </thead>
          <tbody>
            {visible.map((r) => (
              <tr key={r.name} data-featured={r.name === prior}>
                <td>{r.name}</td>
                <td>
                  {r.wins}/{r.trades}
                </td>
                <td>{r.accuracy == null ? "—" : r.accuracy.toFixed(1) + "%"}</td>
                <td>{money(r.net)}</td>
                <td>{r.name in data.added ? r.wins - base.wins : "—"}</td>
                <td>{r.name in data.added ? money(r.net - base.net) : "—"}</td>
                <td>{money(r.stress)}</td>
                <td>{r.active}</td>
                <td>{money(r.drawdown)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <button
        type="button"
        aria-expanded={show}
        onClick={() => {
          setShow(!show);
        }}
      >
        {show ? "Show key comparisons" : "Show every experiment"}
      </button>
      <p>
        Extra wins and net are measured against pooled market context. Each test adds positions only on idle
        ordinary days. Results overlap and cannot be summed.
      </p>
      <details>
        <summary>Added trades after the fixed exclusions</summary>
        {Object.entries(data.added)
          .filter(([k]) => show || k === combined)
          .map(([name, days]) => (
            <div key={name}>
              <strong>{name}</strong>
              {days.length
                ? days.map((d) => (
                    <p key={d.day}>
                      {d.day} · {d.slot} {d.symbols?.join(", ")} · {d.wins}/{d.calls} profitable ·{" "}
                      {money(d.net)}
                    </p>
                  ))
                : " · No additions"}
            </div>
          ))}
      </details>
      <details>
        <summary>How ordinary days are identified</summary>
        <p>
          At 09:18, 1–100 eligible gap stocks, median move within 1% of the open and no high-volatility
          regime. The original confidence, liquidity, downside, sizing and exit rules apply. Costs are
          estimated. The archive informed model selection, so fresh evidence is required.
        </p>
      </details>
    </>
  );
}
export function OrdinaryPanel() {
  const q = useQuery({
    queryKey: ["ordinary-study"],
    retry: false,
    refetchInterval: 300000,
    queryFn: async ({ signal }) => {
      const r = await fetch("/ordinary-study.json", { cache: "no-store", signal });
      if (!r.ok) throw Error("Unavailable");
      return study.parse(await r.json());
    },
  });
  return (
    <details open>
      <summary>Ordinary days · fixed exclusions · paper only</summary>
      {q.data ? (
        <OrdinaryResults data={q.data} />
      ) : (
        <p>{q.isError ? "Ordinary-day comparison unavailable" : "Loading comparison…"}</p>
      )}
    </details>
  );
}
