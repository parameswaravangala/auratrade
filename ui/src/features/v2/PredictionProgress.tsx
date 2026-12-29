import { z } from "zod";
import "./prediction-progress.css";

const text = z.string(),
  number = z.number(),
  stamp = z.iso.datetime();
const report = z.object({
  day: text,
  updated: stamp,
  asOf: stamp.optional(),
  phase: text.optional(),
  auction: z.object({ attempts: number, expected: number, received: number, counts: z.record(text, number) }),
  lines: z.record(
    text,
    z.object({
      names: text.array().max(10),
      hits: text.array().optional(),
      at: stamp.optional(),
      status: text.optional(),
      reasons: z.record(text, text).optional(),
    }),
  ),
  mapped: number.optional(),
  original: number.optional(),
  total: number.optional(),
  live: number.optional(),
  replay: number.optional(),
  factors: z.record(text, z.tuple([number, number])).optional(),
  orders: z
    .array(
      z.object({
        symbol: text,
        seen: stamp,
        valueCrore: number.nullish(),
        customer: text.nullish(),
        period: text.nullish(),
        confidence: text,
      }),
    )
    .optional(),
  orderCount: number.optional(),
  recent: z.array(z.object({ day: text, hits: z.record(text, number) })).optional(),
});
const envelope = z.object({ day: text, progress: report });
const clock = (s: string) => new Date(s).toLocaleTimeString("en-GB", { timeZone: "Asia/Kolkata" });
export function PredictionProgress({ value, now }: { value: unknown; now: number }) {
  const parsed = envelope.safeParse(value);
  if (!parsed.success || parsed.data.day !== parsed.data.progress.day)
    return <p>Prediction progress unavailable for this session.</p>;
  const p = parsed.data.progress,
    a = p.auction;
  const stale =
    now - Date.parse(p.updated) > 180000 ||
    (p.phase === "Live" && p.asOf && now - Date.parse(p.asOf) > 180000);
  const gap = a.attempts > 0 && (!a.expected || a.received / a.expected < 0.8);
  const lines = Object.entries(p.lines);
  return (
    <section className="prediction-progress" aria-label="Prediction progress">
      <header>
        <strong>Prediction progress</strong>
        <small>
          {p.day} · {stale ? "Update delayed" : (p.phase ?? "Waiting for leaders")} ·{" "}
          {clock(p.asOf ?? p.updated)} IST
        </small>
      </header>
      <div className="pp-stats">
        <span className={gap ? "pp-warn" : ""}>
          Auction <b>{a.attempts ? String(a.received) + " / " + String(a.expected) : "Pending"}</b>
        </span>
        <span>
          Sectors <b>{p.total ? String(p.mapped) + " / " + String(p.total) : "Pending"}</b>
        </span>
        <span>
          Orders <b>{p.orderCount ?? "Pending"}</b>
        </span>
        <span>
          Learning{" "}
          <b>
            {p.replay ?? "—"} replay · {p.live ?? "—"} live
          </b>
        </span>
      </div>
      {gap && (
        <p role="status">
          Low auction coverage across {a.attempts} attempts.{" "}
          {Object.entries(a.counts)
            .filter(([, v]) => v)
            .map(([k, v]) => k + " " + String(v))
            .join(" · ") || "No rejection details recorded."}
        </p>
      )}
      <details open>
        <summary>Rankings and overlap with the top ten</summary>
        <p>
          Expand a ranking to see its picks. Bold names match the{" "}
          {p.phase === "Final" ? "closing" : "current"} leaders. Paper trials stay separate from the official
          forecast.
        </p>
        {lines.map(([k, v]) => (
          <details key={k}>
            <summary>
              {k} ·{" "}
              {v.status ??
                (v.names.length === 0
                  ? "No qualifying picks"
                  : v.hits && !stale
                    ? String(v.hits.length) + " of " + String(v.names.length) + " matched"
                    : "Awaiting comparison")}{" "}
              {v.at && " · " + clock(v.at)}
            </summary>
            {v.names.length > 0 ? (
              <ol>
                {v.names.map((s) => (
                  <li key={s}>
                    {!stale && v.hits?.includes(s) ? <strong>{s}</strong> : s}
                    {v.reasons?.[s] && " · " + v.reasons[s]}
                  </li>
                ))}
              </ol>
            ) : (
              <p>No confirmed selections.</p>
            )}
          </details>
        ))}
      </details>
      <details>
        <summary>Overnight orders and sector coverage</summary>
        <p>
          Rechecked against the morning cutoff. Newly recognised headlines cannot change a frozen list. Sector
          coverage was {p.original ?? "—"} at the original freeze and is {p.mapped ?? "—"} with the latest
          reference.
        </p>
        {p.orders?.map((x) => (
          <p key={x.symbol}>
            <b>{x.symbol}</b> · {clock(x.seen)} IST ·{" "}
            {x.valueCrore ? "₹" + String(x.valueCrore) + " crore" : "Amount unknown"} ·{" "}
            {x.customer ?? "Customer unknown"} {x.period} · {x.confidence}
          </p>
        ))}
      </details>
      <details>
        <summary>Learning and daily results</summary>
        <p>
          Historical replay uses lagged prices and volume. Factor adjustments apply to the next experimental
          blend only. Five contributing sessions are required per factor.
        </p>
        {Object.entries(p.factors ?? {}).map(([k, [n, v]]) => (
          <p key={k}>
            {k} · {n} sessions · {n < 5 ? "Warming up" : String(v) + " rank points"}
          </p>
        ))}
        {p.recent?.length ? (
          p.recent.map((x) => (
            <p key={x.day}>
              {x.day} ·{" "}
              {Object.entries(x.hits)
                .map(([k, v]) => k + " " + String(v))
                .join(" · ")}{" "}
              hits
            </p>
          ))
        ) : (
          <p>Waiting for the first verified close.</p>
        )}
      </details>
    </section>
  );
}
