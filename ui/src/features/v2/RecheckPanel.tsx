import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { z } from "zod";

const n = z.number(),
  s = z.string();
const stats = z.object({
  name: s,
  days: n,
  net: n,
  trades: n,
  wins: n,
  active: n,
  stress: n,
  accuracy: n.nullable(),
  drawdown: n,
  buy: n,
});
const model = stats.extend({
  coverage: n,
  idle: n,
  extraDays: n,
  change: n,
  incrementStress: n,
  extra: z.array(z.object({ day: s, time: s, symbol: s, prob: n, buy: n, net: n })),
});
const study = z.object({
  start: s,
  end: s,
  removed: z.array(s).length(3),
  windows: z.record(s, z.object({ base: stats, models: z.array(model).min(1) })),
});
const money = (value: number) => value.toLocaleString("en-IN", { style: "currency", currency: "INR" });
const pct = (value: number | null) => (value === null ? "—" : value.toFixed(1) + "%");
const fixed = "Same three excluded";
export function RecheckResults({ data }: { data: z.infer<typeof study> }) {
  const [period, setPeriod] = useState(fixed);
  const [choice, setChoice] = useState(0);
  const view = data.windows[period];
  if (!view) return <p>Matched comparison unavailable</p>;
  const { base, models } = view;
  const selected = models[choice] ?? models[0];
  if (!selected) return <p>Later results unavailable</p>;
  return (
    <>
      <label>
        Period{" "}
        <select
          value={period}
          onChange={(e) => {
            setChoice(0);
            setPeriod(e.target.value);
          }}
        >
          {Object.keys(data.windows).map((key) => (
            <option key={key}>{key}</option>
          ))}
        </select>
      </label>{" "}
      <label>
        Rule{" "}
        <select
          value={choice}
          onChange={(e) => {
            setChoice(Number(e.target.value));
          }}
        >
          {models.map((m, i) => (
            <option value={i} key={m.name}>
              {m.name}
            </option>
          ))}
        </select>
      </label>
      <p>
        {data.start} – {data.end} · {base.days} dates in view ·{" "}
        {period === "All sessions" ? "No exclusions" : "Removed for both · " + data.removed.join(", ")}
      </p>
      <p role="status">
        <strong>
          {selected.wins - base.wins} / {selected.trades - base.trades} extra trades profitable ·{" "}
          {money(selected.change)} net change
        </strong>{" "}
        · {money(selected.incrementStress)} change with another 20 bp of costs
      </p>
      <p>
        {selected.coverage} dates with usable history · {selected.idle} idle ordinary days available ·{" "}
        {selected.extraDays} days traded by this addition
      </p>
      <div className="p5-table" style={{ overflow: "auto" }}>
        <table>
          <thead>
            <tr>
              {["Portfolio", "Wins / fills", "Win rate", "Net", "Extra 20 bp", "Drawdown", "Buy value"].map(
                (h) => (
                  <th key={h}>{h}</th>
                ),
              )}
            </tr>
          </thead>
          <tbody>
            {[base, selected].map((r) => (
              <tr key={r.name} data-featured={r === selected}>
                <td>{r.name}</td>
                <td>
                  {r.wins} / {r.trades}
                </td>
                <td>{pct(r.accuracy)}</td>
                <td>{money(r.net)}</td>
                <td>{money(r.stress)}</td>
                <td>{money(r.drawdown)}</td>
                <td>{money(r.buy)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <details>
        <summary>Compare all rules on these dates</summary>
        <p>
          Each alternative starts from the same 09:35 portfolio. Additional trades may overlap. Treat small
          samples as exploratory.
        </p>
        <div className="p5-table" style={{ overflow: "auto", maxHeight: "21rem" }}>
          <table>
            <thead>
              <tr>
                {[
                  "Rule",
                  "Dates covered",
                  "Idle days",
                  "Extra wins / fills",
                  "Net change",
                  "Change at +20 bp",
                ].map((h) => (
                  <th key={h}>{h}</th>
                ))}
              </tr>
            </thead>
            <tbody>
              {models.map((r, i) => (
                <tr key={r.name} data-featured={r === selected}>
                  <td>
                    <button
                      type="button"
                      onClick={() => {
                        setChoice(i);
                      }}
                    >
                      {r.name}
                    </button>
                  </td>
                  <td>{r.coverage}</td>
                  <td>{r.idle}</td>
                  <td>
                    {r.wins - base.wins} / {r.trades - base.trades}
                  </td>
                  <td>{money(r.change)}</td>
                  <td>{money(r.incrementStress)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </details>
      <details>
        <summary>Additional trades · {selected.extra.length}</summary>
        {selected.extra.length === 0 ? (
          <p>No new positions cleared the safeguards.</p>
        ) : (
          <div className="p5-table" style={{ overflow: "auto", maxHeight: "18rem" }}>
            <table>
              <thead>
                <tr>
                  {["Date", "Signal IST", "Stock", "Model win estimate", "Buy value", "Net"].map((h) => (
                    <th key={h}>{h}</th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {selected.extra.map((t) => (
                  <tr key={t.day + t.symbol}>
                    <td>{t.day}</td>
                    <td>{t.time}</td>
                    <td>{t.symbol}</td>
                    <td>{pct(t.prob * 100)}</td>
                    <td>{money(t.buy)}</td>
                    <td>{money(t.net)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </details>
      <details>
        <summary>Timing, coverage and limitations</summary>
        <p>
          Existing positions stay unchanged. The sequential rule checks at 09:40, 09:50, 10:00, 10:15, 10:30
          and 10:40 IST. It stops at the first selection or missing checkpoint. Single-time tests are
          alternatives and may overlap.
        </p>
        <p>
          The initial minute screen tried 09:36–09:42 using the original archive. The later study adds
          recovered history. The first check has the widest coverage. Missing later prices never count as
          wins. Entry is simulated one minute after selection. The original cost and early exit rules apply.
        </p>
        <p>
          These are exploratory backtests. The archive informed the test design. Forward paper evidence is
          required.
        </p>
      </details>
    </>
  );
}
export function RecheckPanel() {
  const q = useQuery({
    queryKey: ["recheck-study"],
    retry: false,
    refetchInterval: 300000,
    queryFn: async ({ signal }) => {
      const r = await fetch("/recheck-study.json", { cache: "no-store", signal });
      if (!r.ok) throw Error("Unavailable");
      return study.parse(await r.json());
    },
  });
  return (
    <details open>
      <summary>After 09:35 · matched paper comparison</summary>
      {q.data ? (
        <RecheckResults data={q.data} />
      ) : (
        <p>{q.isError ? "Later comparison unavailable" : "Loading later checks…"}</p>
      )}
    </details>
  );
}
