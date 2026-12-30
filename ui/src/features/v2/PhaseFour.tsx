import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { z } from "zod";
import "./momentum.css";

const n = z.number().int().nonnegative();
const schema = z.object({
  start: z.string(),
  end: z.string(),
  tail: z.string(),
  rows: z.array(
    z.object({
      window: n,
      minute: n,
      name: z.string(),
      active: n,
      calls: n,
      hits: n,
      priced: n,
      declines: n,
      mean: z.number().nullable(),
    }),
  ),
});
const rate = (a: number, b: number) => (b ? ((100 * a) / b).toFixed(2) + "%" : "—");
export function PhaseFour() {
  const { data, isError } = useQuery({
    queryKey: ["omega", "phase4-study"],
    retry: false,
    refetchInterval: 90000,
    queryFn: async ({ signal }) => {
      const r = await fetch("/phase4-summary.json", { signal, cache: "no-store" });
      if (!r.ok) throw Error("Replay unavailable");
      return schema.parse(await r.json());
    },
  });
  if (!data) return <p>{isError ? "Phase 4 replay unavailable" : "Loading Phase 4 replay…"}</p>;
  return <EarlyPanel data={data} />;
}
export function EarlyPanel({ data }: { data: z.infer<typeof schema> }) {
  const [minute, setMinute] = useState(30);
  const [days, setDays] = useState(190);
  const rows = data.rows.filter((r) => r.minute === minute && r.window === days);
  return (
    <details className="momentum" open>
      <summary>Phase 4 · Early detection and remaining return · Paper replay</summary>
      <p>
        {days === 60 ? data.tail : data.start} – {data.end} · Gross returns from the next minute’s open to
        close, before costs.
      </p>
      <label>
        Minutes after open{" "}
        <select
          value={minute}
          onChange={(e) => {
            setMinute(Number(e.target.value));
          }}
        >
          {[5, 10, 15, 20, 30].map((t) => (
            <option key={t} value={t}>
              {t} min
            </option>
          ))}
        </select>
      </label>{" "}
      <label>
        Period{" "}
        <select
          value={days}
          onChange={(e) => {
            setDays(Number(e.target.value));
          }}
        >
          <option value={190}>190 sessions</option>
          <option value={60}>Last 60 sessions</option>
        </select>
      </label>
      <div className="momentum-scroll">
        <table aria-label="Phase 4 replay">
          <thead>
            <tr>
              {[
                "Ranking",
                "Days active",
                "Picks",
                "Hits",
                "Precision",
                "Priced",
                "Declined",
                "Avg. to close",
              ].map((h) => (
                <th key={h}>{h}</th>
              ))}
            </tr>
          </thead>
          <tbody>
            {rows.map((r) => (
              <tr key={r.name} data-featured={r.name === "Balanced"}>
                <th>{r.name}</th>
                <td>
                  {r.active}/{days}
                </td>
                <td>{r.calls}</td>
                <td>{r.hits}</td>
                <td>{rate(r.hits, r.calls)}</td>
                <td>{r.priced}</td>
                <td>{rate(r.declines, r.priced)}</td>
                <td>{r.mean === null ? "—" : r.mean.toFixed(3) + "%"}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <p>
        {minute === 30
          ? "Morning selections and reconstructed Signal use the same 30-minute price."
          : "Select 30 min to compare all five existing rankings."}
      </p>
      <details>
        <summary>How to read the results</summary>
        <p>
          Gain sorts by the move already made. Leader estimates closing top-ten odds. Dual also rewards
          positive continuation. Balanced weighs upside, downside, reversals and past losses by market
          breadth. Selective skips weak setups.
        </p>
        <p>
          Hits count closing leaders. Precision uses all picks. Declines and returns use priced picks. Each
          model learns from 60 prior sessions. Frozen variants stop updating before the last 60 sessions.
          These dates were studied previously.
        </p>
      </details>
    </details>
  );
}
