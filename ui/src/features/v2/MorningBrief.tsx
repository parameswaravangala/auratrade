import { useState } from "react";
import { z } from "zod";
const str = z.string(),
  num = z.number(),
  time = z.iso.datetime();
const story = z.object({ symbol: str, headline: str, source: str, seen: time, shift: num.optional() });
const brief = z.object({
  day: str,
  prior: str,
  asof: time,
  raw: num,
  stories: num,
  positive: num,
  negative: num,
  conflicts: num,
  examples: story.array(),
  headlines: story.array(),
  actions: str.array(),
  sources: str.array(),
  warnings: str.array(),
  headwinds: str.array(),
  fii: num.nullable(),
  dii: num.nullable(),
  world: z.record(
    str,
    z.object({
      day: str,
      close: num,
      trade: time.optional(),
      change: num.optional(),
      live: z.boolean().optional(),
    }),
  ),
});
const payload = z.object({
  at: time,
  plan: str,
  brief: z.object({
    created: time,
    six: brief,
    latest: brief,
    checks: z.record(str, z.object({ at: time, issues: num })),
  }),
  officialAt: time.optional(),
  paperAt: time.optional(),
  officialWarnings: str.array().optional(),
  paperWarnings: str.array().optional(),
  board: z.record(str, z.array(z.object({ symbol: str, reason: str })).length(10)).optional(),
});
const stamp = (s: string) =>
  new Date(s).toLocaleString("en-GB", {
    timeZone: "Asia/Kolkata",
    day: "numeric",
    month: "short",
    hour: "2-digit",
    minute: "2-digit",
  });
const labels = ["primary", "continuation", "exhaustion", "adaptive"];
function Evidence({ info }: { info: z.infer<typeof brief> }) {
  const current = Object.values(info.world).filter((x) => x.live).length;
  return (
    <>
      <p>
        {info.raw} raw items received · {info.stories} stories published and received · {info.positive}{" "}
        positive and {info.negative} adverse company signals · {info.conflicts} conflicting
      </p>
      <p>
        Previous session {info.prior} · FII net ₹{info.fii ?? "—"} cr · DII net ₹{info.dii ?? "—"} cr ·{" "}
        {info.sources.join(", ")}
      </p>
      <p>
        {current} of 13 global instruments updated within 15 minutes of this snapshot ·{" "}
        {info.headwinds.join(" · ")}
      </p>
      {info.warnings.length > 0 && <p role="alert">{info.warnings.join(" · ")}</p>}
      <details>
        <summary>Company filings, headlines and market dates</summary>
        <p>Latest examples · Times received in IST</p>
        <ul>
          {[...info.examples, ...info.headlines].map((x, i) => (
            <li key={i}>
              <strong>{x.symbol || x.source}</strong> · {stamp(x.seen)} ·{" "}
              {x.shift == null ? "News" : x.shift > 0 ? "Positive" : "Adverse"} · {x.headline}
            </li>
          ))}
        </ul>
        <p>Corporate actions only · {info.actions.join(", ") || "None"}</p>
        {Object.entries(info.world).map(([name, w]) => (
          <p key={name}>
            {name} · Close {w.close} on {w.day}{" "}
            {w.trade && w.change != null && (
              <>
                {" "}
                · Trade or candle close {stamp(w.trade)} · {(w.change * 100).toFixed(2)}%{" "}
                {w.live ? "" : "(stale)"}
              </>
            )}
          </p>
        ))}
      </details>
    </>
  );
}
export function MorningBrief({
  value,
  now,
  view,
}: {
  value: unknown;
  now: number;
  view?: "Briefing" | "Rankings";
}) {
  const [list, setList] = useState("primary");
  const parsed = payload.safeParse(value);
  const date = new Date(now + 19800000).toISOString();
  if (date.slice(11, 16) < "06:00") return <p>Overnight intelligence due at 06:00 IST</p>;
  if (
    !parsed.success ||
    parsed.data.brief.six.day !== date.slice(0, 10) ||
    parsed.data.brief.latest.day !== date.slice(0, 10)
  )
    return <p role="status">Today’s morning intelligence unavailable</p>;
  const p = parsed.data,
    { six, latest, created, checks } = p.brief;
  const age = now - Date.parse(p.at);
  return (
    <section className="omega-learning" aria-label="Morning intelligence">
      {(age > 180000 || age < 0) && <p role="alert">Stale morning snapshot · {stamp(p.at)} IST</p>}
      {view !== "Rankings" && (
        <>
          <header>
            <b>Morning briefing</b>
            <span>Through {stamp(latest.asof)} IST</span>
          </header>
          {latest.warnings.length > 0 && <p role="alert">{latest.warnings.join(" · ")}</p>}
          <div className="od-stats">
            <div>
              <span>Stories</span>
              <strong>{latest.stories.toLocaleString("en-IN")}</strong>
              <small>+{latest.stories - six.stories} since 06:00</small>
            </div>
            <div>
              <span>Company signals</span>
              <strong>
                <span className="od-up">{latest.positive}</span> /{" "}
                <span className="od-down">{latest.negative}</span>
              </strong>
              <small>Positive / adverse</small>
            </div>
            <div>
              <span>Global markets</span>
              <strong>
                {Object.values(latest.world).filter((w) => w.live).length} <small>of 13</small>
              </strong>
              <small>Updated in 15 min</small>
            </div>
          </div>
          <div className="od-columns">
            <div>
              <h3>Latest filings</h3>
              {latest.examples.length === 0 && <p>No linked company signals yet.</p>}
              {latest.examples.slice(0, 3).map((x) => (
                <details key={x.symbol} name="brief-filings">
                  <summary>
                    <span className={x.shift != null && x.shift > 0 ? "od-up" : "od-down"}>{x.symbol}</span>{" "}
                    <span>
                      {x.shift != null && x.shift > 0 ? "Positive" : "Adverse"} · {x.source}
                    </span>
                  </summary>
                  <p>{x.headline}</p>
                  <p>Received {stamp(x.seen)} IST</p>
                </details>
              ))}
            </div>
            <div>
              <h3>
                Institutional flows <small>{latest.prior}</small>
              </h3>
              {(
                [
                  ["Foreign", latest.fii],
                  ["Domestic", latest.dii],
                ] as const
              ).map(([label, v]) => (
                <div key={label} className="od-flow">
                  <span>{label}</span>
                  <strong className={v === null ? "" : v >= 0 ? "od-up" : "od-down"}>
                    {v == null ? "Unavailable" : (v > 0 ? "+" : "") + v.toLocaleString("en-IN") + " cr"}
                  </strong>
                  <div>
                    {v != null && (
                      <i
                        style={{
                          width:
                            String(
                              (100 * Math.abs(v)) /
                                Math.max(1, Math.abs(latest.fii ?? 0), Math.abs(latest.dii ?? 0)),
                            ) + "%",
                          background: v >= 0 ? "var(--mint)" : "var(--od-red)",
                        }}
                      />
                    )}
                  </div>
                </div>
              ))}
              <p>Net purchases in ₹ crore. Negative values indicate selling.</p>
            </div>
          </div>
          <details name="brief-detail">
            <summary>
              06:00 IST · Overnight intelligence{" "}
              <small>
                {Date.parse(created) - Date.parse(six.asof) > 120000 ? "Reconstructed" : "Saved"}{" "}
                {stamp(created)} IST
              </small>
            </summary>
            <Evidence info={six} />
          </details>
          <details name="brief-detail">
            <summary>
              Updates through {stamp(latest.asof)} IST · {latest.stories - six.stories} additional stories
            </summary>
            <Evidence info={latest} />
            {["scout", "context", "global"].map((k) => {
              const c = checks[k];
              const late = !c || now - Date.parse(c.at) > (k === "context" ? 2700000 : 900000);
              return (
                <p key={k}>
                  {k} ·{" "}
                  {c
                    ? stamp(c.at) + " IST · " + String(c.issues) + " collection issues"
                    : "No check recorded"}
                  {late && (k !== "global" || date.slice(11, 16) < "09:00") ? " · Check overdue" : ""}
                </p>
              );
            })}
          </details>
        </>
      )}
      {view !== "Briefing" && (
        <>
          <header>
            <b>Top 10 by ranking</b>
            <span>{p.plan === "Not frozen" ? "Paper lists pending" : p.plan}</span>
          </header>
          {!p.board && (
            <div className="od-wait">
              <strong>
                {date.slice(11, 16) < "09:00"
                  ? "Waiting for confirmed rankings"
                  : "No confirmed rankings available"}
              </strong>
              <p>
                Primary starts at 08:30 IST. Paper lists are saved from 08:51 until 09:00 IST on trading days.
              </p>
            </div>
          )}
          <p>Primary is official. The other lists are experiments. Select a stock to see why it ranked.</p>
          <details className="input-checks">
            <summary>
              Forecast inputs {p.officialAt && "· " + stamp(p.officialAt) + " IST"}{" "}
              {(p.officialWarnings?.length ?? 0) + (p.paperWarnings?.length ?? 0) > 0
                ? " · Data warnings"
                : ""}
            </summary>
            <p>
              Primary · {p.officialAt ? stamp(p.officialAt) + " IST" : "Pending"}
              <br />
              Paper · {p.paperAt ? stamp(p.paperAt) + " IST" : "Pending"}
            </p>
            {[...new Set([...(p.officialWarnings ?? []), ...(p.paperWarnings ?? [])])].map((w) => (
              <p key={w} role="alert">
                {w}
              </p>
            ))}
          </details>
          {p.board && (
            <label className="od-mobile">
              Ranking{" "}
              <select
                value={list}
                onChange={(e) => {
                  setList(e.target.value);
                }}
              >
                {labels.map((k) => (
                  <option key={k} value={k}>
                    {k.slice(0, 1).toUpperCase() + k.slice(1)}
                  </option>
                ))}
              </select>
            </label>
          )}
          {p.board && (
            <div className="omega-scroll omega-picks">
              <table>
                <thead>
                  <tr>
                    <th>#</th>
                    {labels.map((k) => (
                      <th key={k} data-current={k === list}>
                        {k.slice(0, 1).toUpperCase() + k.slice(1)}
                      </th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {Array.from({ length: 10 }, (_, i) => (
                    <tr key={i}>
                      <th>{i + 1}</th>
                      {labels.map((k) => {
                        const pick = p.board?.[k]?.[i];
                        return (
                          <td key={k} data-current={k === list}>
                            {pick ? (
                              <details name="rank-reason">
                                <summary>{pick.symbol}</summary>
                                <p>{pick.reason}</p>
                              </details>
                            ) : (
                              "—"
                            )}
                          </td>
                        );
                      })}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </>
      )}
    </section>
  );
}
