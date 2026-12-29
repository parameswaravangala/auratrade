import { useQuery } from "@tanstack/react-query";
import { z } from "zod";
import "./momentum.css";

const n = z.number(),
  text = z.string(),
  counts = z.record(text, n);
const schema = z.object({
  days: n,
  target: n,
  requested: n,
  received: n,
  start: text,
  end: text,
  asOf: z.iso.datetime(),
  through: text,
  universe: n,
  expected: n,
  eligible: n,
  usable: n,
  reachable: n,
  early: n,
  earlyHits: n,
  lead: n,
  original: counts,
  champions: counts,
  failures: counts,
  missed: counts,
  news: n,
  positioned: n,
  rows: z.array(z.object({ name: text, calls: n, hits: n, priced: n, declines: n, mean: n.nullable() })),
});
const live = z.object({
  at: z.iso.datetime(),
  model: text,
  status: text,
  days: n,
  reviewDay: text.optional(),
  calls: n.optional(),
  hits: n.optional(),
  early: n.optional(),
  earlyHits: n.optional(),
  failures: counts.optional(),
  missed: counts.optional(),
  positions: z.boolean().optional(),
  events: n.optional(),
  picks: z.array(
    z.object({ symbol: text, setup: text, confidence: n.nullable(), sample: n, event: text, score: n }),
  ),
});
const rate = (value: number, total: number) => (total ? ((100 * value) / total).toFixed(2) + "%" : "—");
const groups = (items: Record<string, number>) =>
  Object.entries(items)
    .map(([k, v]) => k + " " + String(v))
    .join(" · ") || "None";
const format = (value: number) => value.toLocaleString("en-IN");

export function PhaseThree({
  value,
  now,
  expanded = false,
}: {
  value: unknown;
  now: number;
  expanded?: boolean;
}) {
  const { data } = useQuery({
    queryKey: ["omega", "phase3-study"],
    refetchInterval: 90000,
    retry: false,
    queryFn: async ({ signal }) => {
      const response = await fetch("/phase3-summary.json", { cache: "no-store", signal });
      if (!response.ok) throw Error("Summary pending");
      return schema.parse(await response.json());
    },
  });
  return <PhasePanel data={data} now={now} value={value} expanded={expanded} />;
}

export function PhasePanel({
  data,
  now,
  value,
  expanded,
}: {
  data: z.infer<typeof schema> | undefined;
  now: number;
  value: unknown;
  expanded: boolean;
}) {
  const parsed = live.safeParse(value);
  const d = parsed.success ? parsed.data : undefined;
  const age = d ? now - Date.parse(d.at) : Infinity;
  const fresh = age >= 0 && age < 120000 ? d : undefined;
  return (
    <section className="prediction-progress momentum" aria-label="Phase 3">
      <header>
        <strong>Phase 3 · All eligible stocks</strong>
        <span>Paper only · {fresh?.status ?? "No current scan"}</span>
      </header>
      {fresh && (
        <details>
          <summary>
            {fresh.model} · {fresh.picks.length} opening calls
          </summary>
          <p>
            Prior index positions {fresh.positions ? "available" : "unavailable"} · {fresh.events ?? 0} filing
            signals
          </p>
          {fresh.picks.map((p) => (
            <p key={p.symbol}>
              <b>{p.symbol}</b> · {p.setup} · {p.event || "No catalyst"} · Score {p.score} ·{" "}
              {p.confidence === null ? "Calibrating" : rate(p.confidence, 1) + " historical upside frequency"}{" "}
              ({p.sample} observations)
            </p>
          ))}
        </details>
      )}
      {d?.reviewDay && (
        <details>
          <summary>
            Live EOD · {d.reviewDay} · {d.hits}/{d.calls} hits
          </summary>
          <p>
            {d.earlyHits} leaders in {d.early} early alerts · {d.days} recent reviews
          </p>
          <p>Declines · {groups(d.failures ?? {})}</p>
          <p>Misses · {groups(d.missed ?? {})}</p>
        </details>
      )}
      {!data ? (
        <p>Waiting for the historical replay report.</p>
      ) : (
        <>
          <div className="pp-stats">
            <span>
              Sessions scored
              <b>
                {data.days} / {data.target}
              </b>
            </span>
            <span>
              Stock-months collected
              <b>
                {format(data.received)} / {format(data.requested)}
              </b>
            </span>
            <span>
              Distinct stocks<b>{format(data.universe)}</b>
            </span>
          </div>
          <details open={expanded}>
            <summary>
              {data.days === data.target ? "Replay results" : "Replay in progress"} · {data.start} to{" "}
              {data.end}
            </summary>
            <progress
              style={{ width: "100%" }}
              aria-label="Archive coverage"
              max={data.requested}
              value={data.received}
            />
            <p>
              Updated {new Date(data.asOf).toLocaleString("en-IN", { timeZone: "Asia/Kolkata" })} IST
              {now - Date.parse(data.asOf) > 600000 && data.days < data.target ? " · Report delayed" : ""}
            </p>
            <p>
              Archived morning hits over all {data.target} sessions · {groups(data.original)}
            </p>
            {data.days === 0 ? (
              <p>Waiting for the first complete request set. Missing results are not counted as zero.</p>
            ) : (
              <>
                <p>
                  Through {data.through} · {format(data.usable)} of {format(data.eligible)} eligible
                  stock-days have complete opening bars. {data.reachable} of {data.days * 10} leaders were
                  observable.
                </p>
                <div className="momentum-scroll" role="region" tabIndex={0} aria-label="Phase 3 comparison">
                  <table>
                    <thead>
                      <tr>
                        {["Ranking", "Hits", "Calls", "Precision", "Priced", "Declined", "To close"].map(
                          (h) => (
                            <th key={h}>{h}</th>
                          ),
                        )}
                      </tr>
                    </thead>
                    <tbody>
                      {data.rows.map((r) => (
                        <tr key={r.name} data-featured={r.name === "Phase 3"}>
                          <th>{r.name}</th>
                          <td>{r.hits}</td>
                          <td>{r.calls}</td>
                          <td>{rate(r.hits, r.calls)}</td>
                          <td>{r.priced}</td>
                          <td>{rate(r.declines, r.priced)}</td>
                          <td>{r.mean === null ? "—" : String(r.mean) + "%"}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
                <p>
                  {data.earlyHits} leaders in {data.early} distinct early alerts · Mean lead{" "}
                  {data.earlyHits ? (data.lead / data.earlyHits).toFixed(1) : "—"} min before the cutoff.
                </p>
                <details>
                  <summary>Learning and missed leaders</summary>
                  <p>Selected models by day · {groups(data.champions)}</p>
                  <p>Declines · {groups(data.failures)}</p>
                  <p>Missed leaders · {groups(data.missed)}</p>
                  <p>
                    Promotion needs 40 training and 20 validation sessions, positive improvement after 0.2%
                    assumed costs, 50 validation calls and no loss of leader hits.
                  </p>
                  <p>
                    {data.news} filing signals · Prior institutional index positions available for{" "}
                    {data.positioned} sessions. Index positions describe market context, not individual
                    buying.
                  </p>
                </details>
              </>
            )}
            <details>
              <summary>What is being tested?</summary>
              <p>
                Target {format(data.expected)} eligible stock-days. Four original morning lists, reconstructed
                Signal and three paper challengers compete against Phase 3. Alerts begin one minute after
                open. Only the 30-minute snapshot counts in the table.
              </p>
              <p>
                To close is the gross move from the next bar open to the recorded daily close. Missing prices
                are excluded. Historical symbol mapping, adjusted quotes, incomplete opening bars and initial
                filing history can affect results. Live scans approximate minute candles.
              </p>
            </details>
          </details>
        </>
      )}
    </section>
  );
}
