import { z } from "zod";
const s = z.string(),
  n = z.number();
const signal = z.object({
  symbol: s,
  reason: s,
  at: s,
  source: s.optional(),
  published: s.optional(),
  seen: s.optional(),
  gain: n.optional(),
  multiple: n.optional(),
});
const pulse = z.object({
  day: s,
  updated: s,
  auction: s,
  scans: n,
  status: s.array(),
  groups: z.array(z.object({ kind: s, count: n, hits: n.nullable(), items: signal.array() })),
});
const time = (t: string) => new Date(t).toLocaleTimeString("en-GB", { timeZone: "Asia/Kolkata" });
export function EarlySignals({ value, now }: { value: unknown; now: number }) {
  const parsed = pulse.safeParse(value);
  if (!parsed.success) return <p>Early signal feed unavailable</p>;
  const p = parsed.data;
  return (
    <section aria-label="Early signals" className="omega-learning pi">
      <details>
        <summary>
          Early observations · {p.groups.map((g) => g.kind + " " + String(g.count)).join(" · ")}
        </summary>
        <p>
          {p.day} · {time(p.updated)} IST · {now - Date.parse(p.updated) > 180000 ? "Saved data · " : ""}
          {p.status.join(" · ") || "Collecting"} · Separate from forecasts
        </p>
        <p>
          09:00–09:08 auction · {p.auction}. Volume window {p.scans}/3 scans.
        </p>
        {p.groups.map((g) => (
          <details key={g.kind}>
            <summary>
              {g.kind} · {g.count} distinct stocks ·{" "}
              {g.hits === null ? "Unscored" : String(g.hits) + " closing leaders"}
            </summary>
            <p>
              {g.kind === "Filing"
                ? "06:00–10:15 IST · first category match in up to 30 days of available NSE/BSE headlines since the prior close. Keyword match only."
                : "09:15–10:15 IST · volume per second doubled across three scans, price rose above open and previous close, latest interval turnover estimated at ₹10 lakh or more."}{" "}
              Latest ten first observations.
            </p>
            {g.items.map((x) => (
              <p key={x.symbol}>
                <strong>{x.symbol}</strong> · {time(x.at)} IST · {x.reason}{" "}
                {x.multiple !== undefined && x.gain !== undefined
                  ? String(x.multiple) + "× · " + x.gain.toFixed(2) + "% already gained"
                  : x.source}
                {x.published && x.seen && (
                  <>
                    {" "}
                    · published{" "}
                    {new Date(x.published).toLocaleString("en-IN", {
                      timeZone: "Asia/Kolkata",
                    })}{" "}
                    · received {new Date(x.seen).toLocaleString("en-IN", { timeZone: "Asia/Kolkata" })} IST
                  </>
                )}
              </p>
            ))}
          </details>
        ))}
      </details>
    </section>
  );
}
