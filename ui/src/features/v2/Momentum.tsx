import { z } from "zod";
import study from "./momentumStudy.json";
import "./momentum.css";

const n = z.number(),
  text = z.string();
const live = z.object({
  at: z.iso.datetime(),
  status: text,
  days: n,
  blocked: text.array(),
  withdrawals: text.array(),
  lists: z.record(text, text.array()),
  reviewDay: text.optional(),
  failures: z.record(text, n).optional(),
  paths: z.record(text, n).optional(),
  summary: z.record(text, n.array()).optional(),
  rows: z.array(
    z.object({
      symbol: text,
      state: text,
      tag: text,
      risks: text.array(),
      age: n,
      ratio: n,
      pace: n,
      breadth: n,
      relative: n,
      history: n.nullable().array(),
      scores: z.record(text, n),
    }),
  ),
});
const rate = (loss: number, count: number) => (count ? `${((100 * loss) / count).toFixed(1)}%` : "—");
const periods = ["5", "15", "30", "60", "close"];
const label = (h: string) => (h === "close" ? "Close" : h + "m");

export function Momentum({
  value,
  now,
  expanded = false,
}: {
  value: unknown;
  now: number;
  expanded?: boolean;
}) {
  const parsed = live.safeParse(value);
  const data = parsed.success ? parsed.data : undefined;
  const delta = data ? now - Date.parse(data.at) : Infinity;
  const current = data && delta >= 0 && delta < 120000 ? data : undefined;
  const model = study.rows.find((r) => r.name === "Momentum");
  return (
    <section className="prediction-progress momentum" aria-label="Momentum intelligence">
      <header>
        <strong>Momentum intelligence</strong>
        <span>Paper only · {current?.status ?? "No current scan"}</span>
      </header>
      <div className="pp-stats">
        <span>
          Replay · {study.days} sessions<b>{model?.hits} top-ten hits</b>
        </span>
        <span>
          Declined after 09:45<b>{model ? rate(model.declines, model.priced) : "—"}</b>
        </span>
        <span>
          Before 09:45<b>{study.earlyHits} leader alerts</b>
        </span>
      </div>
      {current && (
        <details>
          <summary>
            Live calls · {current.lists.close?.length ?? 0} to close · {current.withdrawals.length} withdrawn
          </summary>
          {periods.map((h) => (
            <div key={h}>
              <b>{label(h)}</b> {current.lists[h]?.join(", ") || "No call"}
            </div>
          ))}
          {current.withdrawals.length > 0 && (
            <p>Withdrawn from close list · {current.withdrawals.join(", ")}. Original calls remain scored.</p>
          )}
          {current.rows.map((r) => (
            <details key={r.symbol}>
              <summary>
                {r.symbol} · {r.state} · {r.risks.join(", ") || r.tag}
              </summary>
              <div>
                Close rank {r.history.map((x) => x ?? "—").join(" → ")} · Volume {r.ratio}× previous 5m /{" "}
                {r.pace}× recent average · Burst {r.age === 35 ? "absent" : String(r.age) + "m ago"}
              </div>
              <div>
                Breadth {rate(r.breadth, 1)} · Relative move {r.relative} pp · Scores{" "}
                {periods.map((h) => label(h) + " " + String(r.scores[h])).join(" · ")}
              </div>
            </details>
          ))}
        </details>
      )}
      {data?.reviewDay && (
        <details>
          <summary>
            EOD · {data.reviewDay} · {data.days} sessions reviewed
          </summary>
          {Object.entries(data.summary ?? {}).map(([h, v]) => (
            <div key={h}>
              {label(h)} · {v[0]} declines / {v[1]} priced calls
            </div>
          ))}
          <p>
            {Object.entries(data.paths ?? {})
              .map(([k, v]) => k + " " + String(v))
              .join(", ")}
          </p>
          <p>
            Declines by setup ·{" "}
            {Object.entries(data.failures ?? {})
              .map(([k, v]) => k + " " + String(v))
              .join(", ") || "None"}
          </p>
          <p>Suppressed setups · {data.blocked.join(", ") || "None"}</p>
        </details>
      )}
      <details open={expanded}>
        <summary>
          Compare five rankings · {study.start} to {study.end}
        </summary>
        <p>
          112 sampled stocks · {study.coverage} with usable quotes per session · {study.available} of{" "}
          {study.days * 10} market leaders observable at cutoff.
        </p>
        <div className="momentum-scroll" tabIndex={0} role="region" aria-label="Ranking comparison">
          <table>
            <thead>
              <tr>
                {["Ranking", "Hits", "Calls", "Declined", "Priced", ...periods.map(label)].map((k) => (
                  <th key={k}>{k}</th>
                ))}
              </tr>
            </thead>
            <tbody>
              {study.rows.map((r) => (
                <tr key={r.name} data-featured={r.name === "Momentum"}>
                  <th>{r.name}</th>
                  <td>{r.hits}</td>
                  <td>{r.calls}</td>
                  <td>{rate(r.declines, r.priced)}</td>
                  <td>{r.priced}</td>
                  {r.horizons.map((v, i) => (
                    <td key={periods[i]} title={String(r.samples[i]) + " priced"}>
                      {Number.isFinite(v) ? String(v) + "%" : "—"}
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        <p>
          Hits count market top-ten matches. Calls and declines use the close list. Percentages show mean
          gross moves from the 09:45 bar open. Close uses the final bar open. Momentum selects separately for
          each horizon.
        </p>
        <details>
          <summary>Early alerts and learning</summary>
          <p>
            {study.earlyHits} leaders in {study.earlyCalls} distinct stock-day alerts at 09:30–09:40. Mean
            lead {study.lead} min. {rate(study.earlyLosses, study.earlyPriced)} declined by the close proxy.
            Multiple scans allow more selections.
          </p>
          <p>
            {study.blockedDays} sessions with exclusions. A setup needs over 60% declines and negative average
            moves in both prior windows (30 then 10 sessions, at least 15 calls each). Unguarded shows the
            same rules without exclusions.
          </p>
          <p>
            Declines by setup ·{" "}
            {Object.entries(study.misses)
              .map(([k, v]) => k + " " + String(v))
              .join(", ")}
          </p>
        </details>
        <details>
          <summary>Coverage and limitations</summary>
          <p>
            Four morning models reranked in a fixed sample of later index members. Signal uses reconstructed
            five-minute bursts and NSE filings from {study.newsStart}, with incomplete initial news history.
            Current sector mapping and adjusted prices may bias results. The shortened October 21 session uses
            opening-relative times. Missing exits are excluded. No costs, fills or slippage modeled.
          </p>
        </details>
      </details>
    </section>
  );
}
