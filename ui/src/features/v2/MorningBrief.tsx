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
        {current} of 13 global instruments updated within 15 minutes of this snapshot · {info.headwinds.join(" · ")}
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
                · Trade or candle close {stamp(w.trade)} · {(w.change * 100).toFixed(2)}% {w.live ? "" : "(stale)"}
              </>
            )}
          </p>
        ))}
      </details>
    </>
  );
}
export function MorningBrief({ value, now }: { value: unknown; now: number }) {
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
      <header>
        <b>06:00 IST · Overnight intelligence</b>
        <span>
          {six.day} · {Date.parse(created) - Date.parse(six.asof) > 120000 ? "Reconstructed" : "Saved"}{" "}
          {stamp(created)} IST
        </span>
      </header>
      {(age > 180000 || age < 0) && <p role="alert">Stale snapshot · {stamp(p.at)} IST</p>}
      <Evidence info={six} />
      <details>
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
              {c ? stamp(c.at) + " IST · " + String(c.issues) + " collection issues" : "No check recorded"}
              {late && (k !== "global" || date.slice(11, 16) < "09:00") ? " · Check overdue" : ""}
            </p>
          );
        })}
      </details>
      <details open={!!p.board}>
        <summary>Top 10 by ranking · {p.plan}</summary>
        <p>
          Primary is official. The other rankings are paper experiments. Select any stock for its ranking
          evidence.
        </p>
        <p>
          Primary inputs · {p.officialAt ? stamp(p.officialAt) + " IST" : "Awaiting forecast"} · Paper inputs
          · {p.paperAt ? stamp(p.paperAt) + " IST" : "Awaiting confirmed plan"}
        </p>
        {[...(p.officialWarnings ?? []), ...(p.paperWarnings ?? [])].map((w, i) => (
          <p key={i} role="alert">
            {w}
          </p>
        ))}
        {p.board && (
          <div className="omega-scroll omega-picks">
            <table>
              <thead>
                <tr>
                  <th>#</th>
                  {labels.map((k) => (
                    <th key={k}>{k.slice(0, 1).toUpperCase() + k.slice(1)}</th>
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
                        <td key={k}>
                          {pick ? (
                            <details>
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
      </details>
    </section>
  );
}
