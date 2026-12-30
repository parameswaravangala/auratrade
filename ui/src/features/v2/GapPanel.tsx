import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { z } from "zod";
import "./phase-five.css";

const n = z.number(),
  s = z.string(),
  opt = n.nullable();
const stats = z.object({
  name: s,
  days: n,
  active: n,
  calls: n,
  priced: n,
  tested: n,
  correct: n,
  accuracy: opt,
  baseline: opt,
  remaining: opt,
  net: opt,
  stress: opt,
  withoutBest: opt,
  profit: n,
  complete: n,
  wins: n,
  brier: opt,
  ci: z.array(n).nullable(),
});
const study = z.object({ start: s, end: s, split: s, warmup: n, windows: z.record(s, z.array(stats)) });
const pick = z.object({
  symbol: s,
  probability: n,
  win: n.optional(),
  upside: n.optional(),
  net: n.optional(),
  guarded: z.boolean().optional(),
  gap: n.optional(),
  filings: n.optional(),
});
const stage = z.object({
  time: s,
  state: s,
  sessions: n,
  missed: n,
  plan: z.object({ at: s, eligible: n, picks: z.array(pick) }).nullable(),
  last: z
    .object({
      day: s,
      missed: z.boolean(),
      calls: n,
      priced: n,
      net: n,
      correct: n.optional(),
      answered: n.optional(),
      listed: n.optional(),
    })
    .nullable(),
});
const live = z.object({ day: s, first: s, at: s, status: s, stages: z.array(stage) });
function useGap<T>(name: string, schema: z.ZodType<T>) {
  return useQuery({
    queryKey: ["omega-gap", name],
    refetchInterval: name === "live" ? 15000 : 300000,
    retry: false,
    queryFn: async ({ signal }) => {
      const response = await fetch("/gap-" + name + ".json", { signal, cache: "no-store" });
      if (!response.ok) throw Error("Missing report");
      return schema.parse(await response.json());
    },
  });
}
const pct = (v: number | null | undefined, d = 2) => (v == null ? "—" : v.toFixed(d) + "%");
const prob = (v?: number) => (v == null ? "—" : pct(v * 100, 1));
const header = (cols: string[]) => (
  <thead>
    <tr>
      {cols.map((c) => (
        <th key={c}>{c}</th>
      ))}
    </tr>
  </thead>
);

export function GapStudy({ data }: { data: z.infer<typeof study> }) {
  const [period, setPeriod] = useState("Frozen");
  const rows = data.windows[period] ?? [];
  return (
    <>
      <label>
        Period or market breadth{" "}
        <select
          value={period}
          onChange={(e) => {
            setPeriod(e.target.value);
          }}
        >
          {Object.keys(data.windows).map((k) => (
            <option key={k} value={k}>
              {k === "Frozen" ? "Final 200 · frozen" : k === "Full" ? "All 1,000 sessions" : k}
            </option>
          ))}
        </select>
      </label>
      <p>
        {period === "Frozen" ? data.split : data.start} to {data.end} · {rows[0]?.days ?? 0} sessions ·
        Simulated only
      </p>
      {rows
        .filter((r) => r.name.endsWith("Guarded"))
        .map((r) => (
          <p key={r.name}>
            <strong>{r.name}</strong> · {r.priced} priced · ₹{r.profit.toFixed(0)} net · {pct(r.net, 3)} on
            priced capital · {pct(r.withoutBest, 3)} without best day
          </p>
        ))}
      <div className="p5-table" style={{ overflow: "auto" }}>
        <table>
          {header([
            "Model",
            "Accuracy",
            "Baseline",
            "After entry",
            "Net",
            "Extra 20 bp cost",
            "Without best day",
            "Priced / calls",
            "Active days",
            "Correct / tested",
            "Brier",
          ])}
          <tbody>
            {rows.map((r) => (
              <tr key={r.name} data-featured={r.name.endsWith("Guarded")}>
                <th>{r.name}</th>
                <td>{pct(r.accuracy, 1)}</td>
                <td>{pct(r.baseline, 1)}</td>
                <td>{pct(r.remaining, 1)}</td>
                <td>
                  {pct(r.net, 3)}
                  {r.priced < r.calls ? " partial" : ""}
                </td>
                <td>{pct(r.stress, 3)}</td>
                <td>{pct(r.withoutBest, 3)}</td>
                <td>
                  {r.priced}/{r.calls}
                </td>
                <td>{r.active}</td>
                <td>
                  {r.correct}/{r.tested}
                </td>
                <td>{r.brier?.toFixed(3) ?? "—"}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <details>
        <summary>What counts as correct?</summary>
        <p>
          08:55 measures top-ten precision for openings up at least 2%. Baseline is the average universe rate.
          Later scans classify a close above or below the open, excluding ties. Baseline always predicts
          reversal. After entry checks the same forecast against the delayed price.
        </p>
        <p>
          Continuation accuracy covers all observed gap-ups. Returns cover up to ten picks. Positive requires
          a continuation forecast and positive expected net. Guarded also requires at least 55% modeled win
          probability, 0.15% estimated net and ₹10 lakh turnover in the last minute. Maximum three picks.
        </p>
        <p>
          Net uses priced capital with whole shares, a close exit and modeled costs. Missing fills can bias
          returns. Risk on means over 60% advanced on the prior day, risk off below 40%. Brier measures
          probability error, lower is better. {data.warmup} earlier sessions seeded the first fit. These
          historical dates have been studied before.
        </p>
        {rows
          .filter((r) => r.name.endsWith("Guarded"))
          .map((r) => (
            <p key={r.name}>
              {r.name} · {r.wins} wins · 95% range for daily portfolio return on {r.complete} complete days
              including cash {r.ci?.map((v) => pct(v, 3)).join(" to ") ?? "unavailable"}
            </p>
          ))}
      </details>
    </>
  );
}
export function GapLive({ data, now }: { data: z.infer<typeof live>; now: number }) {
  const stale = Math.abs(now - Date.parse(data.at)) > 90000;
  return (
    <>
      <p role="status">
        {stale ? "Stale observer · forecasts hidden" : data.status} · {data.day} · Tracking from {data.first}
      </p>
      {data.stages.map((r) => {
        const early = r.time === "08:55",
          a = r.plan,
          v = r.last;
        return (
          <details key={r.time} open={!stale && !!a}>
            <summary>
              {r.time} IST · {early ? "Opening gaps" : "Continuation or reversal"} · {r.state}
            </summary>
            {stale || !a ? (
              <p>No current forecast available.</p>
            ) : (
              <>
                <p>
                  {a.eligible} {early ? "eligible stocks" : "observed gap-ups"} ·{" "}
                  {early
                    ? "Probability of opening at least 2% higher"
                    : "Direction compares close with open. Upside and net estimate the move after entry."}
                </p>
                {a.picks.length === 0 ? (
                  <p>No qualifying stocks.</p>
                ) : (
                  <div className="p5-table" style={{ overflow: "auto" }}>
                    <table>
                      {header(
                        early
                          ? ["Stock", "Gap probability", "Overnight filings"]
                          : [
                              "Stock",
                              "Gap",
                              "Forecast",
                              "Continuation",
                              "Upside",
                              "Net",
                              "Win probability",
                              "Paper filter",
                            ],
                      )}
                      <tbody>
                        {a.picks.map((p) => (
                          <tr key={p.symbol} data-featured={p.guarded}>
                            <th>{p.symbol}</th>
                            {early ? (
                              <>
                                <td>{prob(p.probability)}</td>
                                <td>{p.filings}</td>
                              </>
                            ) : (
                              <>
                                <td>{pct(p.gap)}</td>
                                <td>{p.probability >= 0.5 ? "Continue" : "Reverse"}</td>
                                <td>{prob(p.probability)}</td>
                                <td>{pct(p.upside)}</td>
                                <td>{pct(p.net)}</td>
                                <td>{prob(p.win)}</td>
                                <td>
                                  {r.state.startsWith("Rejected")
                                    ? "Blocked"
                                    : p.guarded
                                      ? "Passed"
                                      : "Skipped"}
                                </td>
                              </>
                            )}
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                )}
              </>
            )}
            <p>
              {r.sessions} forward reviews · {r.missed} missed windows
            </p>
            {v && (
              <p>
                {v.day} ·{" "}
                {v.missed ? (
                  "Missed forecast"
                ) : (
                  <>
                    {v.correct}/{v.answered} correct on scored names · {v.listed} listed · {v.priced}/
                    {v.calls} priced ·{" "}
                    {v.priced < v.calls
                      ? "Incomplete"
                      : v.calls
                        ? "Paper net ₹" + v.net.toFixed(2)
                        : "No paper trades"}
                  </>
                )}
              </p>
            )}
          </details>
        );
      })}
      <p>
        Observation only. After ten active days, missing fills, nonpositive stressed net, dependence on the
        best day or fewer than 40% winning days block the filter. Rejected signals remain in the audit log.
      </p>
    </>
  );
}
function Replay() {
  const q = useGap("study", study);
  return q.data ? (
    <GapStudy data={q.data} />
  ) : (
    <p>{q.isError ? "Gap replay unavailable" : "Loading replay…"}</p>
  );
}
function Observer({ now }: { now: number }) {
  const q = useGap("live", live);
  return q.data ? (
    <GapLive data={q.data} now={now} />
  ) : (
    <p>{q.isError ? "Gap observer unavailable" : "Loading observer…"}</p>
  );
}
export function GapPanel({ backtest, now }: { backtest: boolean; now: number }) {
  return (
    <details open>
      <summary>Opening gaps · {backtest ? "1,000 sessions" : "forward paper study"}</summary>
      {backtest ? <Replay /> : <Observer now={now} />}
    </details>
  );
}
