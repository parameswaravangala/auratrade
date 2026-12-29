import { z } from "zod";
import type { ScoreDay } from "./ComparisonScorecard";
import "./five-card.css";

const str = z.string(),
  num = z.number(),
  stamp = z.iso.datetime();
const card = z.object({
  asOf: stamp.optional(),
  signal: z.object({ names: str.array().min(1).max(10), at: stamp, scan: stamp }).optional(),
  means: z.record(str, z.tuple([num, num])),
  leaders: z.record(
    str,
    z.object({
      primary: num.nullish(),
      excluded: str.nullish(),
      swapped: str.array(),
      why: str.optional(),
      radar: z.tuple([stamp, num, num]).optional(),
      volume: z.tuple([stamp, num]).optional(),
    }),
  ),
  learning: z
    .object({
      exclusion: str.optional(),
      warmup: num.optional(),
      at: stamp.optional(),
      factors: z.record(str, z.tuple([num.nullable(), num, num, num.nullable()])).optional(),
    })
    .nullish(),
});
const feed = z.object({ day: str, updated: stamp, status: str, cards: z.record(str, z.unknown()) });
const learning = z.object({
  recent: z.array(z.object({ day: str, details: z.array(z.object({ symbol: str, notes: str.array() })) })),
});
const labels: Record<string, string> = {
  primary: "Primary",
  continuation: "Continuation",
  exhaustion: "Exhaustion",
  adaptive: "Adaptive",
  signal: "09:45 signal",
};
const clock = (s: string) => new Date(s).toLocaleTimeString("en-GB", { timeZone: "Asia/Kolkata" });
const pct = (value?: number | null) => (value == null ? "—" : (value * 100).toFixed(2) + "%");
const list = (names: string[]) => names.join(", ") || "None";
function timing(a: string, b: string) {
  const minutes = (Date.parse(b) - Date.parse(a)) / 60000;
  return minutes === 0
    ? "at radar entry"
    : Math.abs(minutes).toFixed(1) + (minutes > 0 ? " min before radar" : " min after radar");
}

export function FiveCard({
  day: d,
  sessions,
  value,
  progress,
  now,
}: {
  day: ScoreDay;
  sessions: ScoreDay[];
  value: unknown;
  progress: unknown;
  now: number;
}) {
  const packet = feed.safeParse(value).data;
  const data = card.safeParse(packet?.cards[d.day]).data;
  const notes = learning.safeParse(progress).data?.recent.find((x) => x.day === d.day)?.details;
  const closes = sessions.filter((x) => x.phase === "Final" && x.day <= d.day && x.top.length === 10);
  const ready = d.top.length === 10;
  const final = d.phase === "Final";
  const confirmed = data?.signal;
  const ranks = Object.entries(labels).map(([key, label]) => {
    const rank = key === "signal" ? confirmed : d.ranks[key];
    return { key, label, rank, hits: rank?.names.filter((s) => d.top.includes(s)) ?? [] };
  });
  const signal = ranks.find((x) => x.key === "signal");
  const morning = ranks.slice(0, 4);
  const complete = ranks.every((x) => x.rank);
  const found = d.top.filter((s) => ranks.some((x) => x.hits.includes(s)));
  const stale = packet && packet.day === d.day && now - Date.parse(packet.updated) > 180000;
  const learn = data?.learning;
  const factors = Object.entries(learn?.factors ?? {});
  return (
    <section className="five-card" aria-label="Five ranking comparison">
      <div className="fc-heading">
        <strong>Five rankings</strong>
        <span>
          {ready
            ? complete
              ? String(found.length) + "/10 distinct leaders"
              : "Partial comparison"
            : "Awaiting leaders"}
        </span>
      </div>
      <div className="fc-grid" role="group" aria-label="Ranking scores">
        <div className="fc-line fc-label">
          <span>Ranking</span>
          <span>Confirmed</span>
          <span>Hits</span>
          <span>From 09:45</span>
        </div>
        {ranks.map(({ key, label, rank, hits }) => {
          const move = data?.means[key];
          return (
            <details key={key}>
              <summary className="fc-line">
                <b>{label}</b>
                <span>{rank ? clock(rank.at) : final ? "Unscored" : "Pending"}</span>
                <strong>{rank && ready ? String(hits.length) + "/" + String(rank.names.length) : "—"}</strong>
                <span>{rank && ready && move && move[1] === rank.names.length ? pct(move[0]) : "—"}</span>
              </summary>
              {rank ? (
                <>
                  <p>In rank order · {list(rank.names)}</p>
                  {ready && (
                    <>
                      <p>
                        Leaders · {list(hits)}. Outside the top ten ·{" "}
                        {list(rank.names.filter((s) => !hits.includes(s)))}.
                      </p>
                      {key !== "signal" && confirmed && signal && (
                        <p>
                          09:45 gained {list(signal.hits.filter((s) => !hits.includes(s)))} · lost{" "}
                          {list(hits.filter((s) => !signal.hits.includes(s)))} vs {label}.
                        </p>
                      )}
                      {move && move[1] !== rank.names.length && (
                        <p>
                          Partial mean {pct(move[0])} across {move[1]} priced picks.
                        </p>
                      )}
                    </>
                  )}
                </>
              ) : (
                <p>
                  {key === "signal" && packet?.day === d.day
                    ? packet.status
                    : "No verified receipt for this session."}
                </p>
              )}
            </details>
          );
        })}
      </div>
      <p>
        IST ·{" "}
        {confirmed
          ? "Mean price change from the " + clock(confirmed.scan) + " scan, before costs."
          : "Only confirmed lists count. The intraday list locks at 09:45."}{" "}
        {data?.asOf && confirmed && !final && "Returns as of " + clock(data.asOf) + " IST. "}
        {stale && "Signal feed overdue."}
      </p>
      {ready && complete && (
        <p>
          Only in the 09:45 list ·{" "}
          {list((signal?.hits ?? []).filter((s) => !morning.some((x) => x.hits.includes(s))))}. Missed by all
          five · {list(d.top.filter((s) => !found.includes(s)))}.
        </p>
      )}
      <details>
        <summary>Detection times and missed leaders</summary>
        <p>
          First saved radar top-ten scan, volume observation and confirmed pick times are separate. Missing
          times indicate unavailable evidence.
        </p>
        {!ready && <p>Waiting for ten eligible leaders.</p>}
        {d.top.map((s) => {
          const info = data?.leaders[s],
            first = d.first[s],
            radar = info?.radar,
            v = info?.volume;
          const picks = ranks
            .filter((x) => x.hits.includes(s))
            .sort((a, b) => (a.rank?.at ?? "").localeCompare(b.rank?.at ?? ""));
          const earliest = picks[0]?.rank?.at;
          const missed = ranks.filter((x) => x.rank && !x.hits.includes(s));
          const reason = notes?.find((x) => x.symbol === s)?.notes;
          return (
            <details key={s}>
              <summary>
                {s} · {pct(d.gains[s])} · {earliest ? "first pick " + clock(earliest) : "no confirmed pick"}
              </summary>
              <p>
                Radar top 50 ·{" "}
                {radar ? clock(radar[0]) + " at " + pct(radar[1]) + " · #" + String(radar[2]) : "—"}
                <br />
                Radar top 10 · {first ? clock(first.at) + " at " + pct(first.gain) : "—"}
                <br />
                Volume alert · {v ? clock(v[0]) + " at " + pct(v[1]) : "—"}
              </p>
              {picks.map((x) => (
                <p key={x.key}>
                  {x.label} #{(x.rank?.names.indexOf(s) ?? -1) + 1} · {x.rank && clock(x.rank.at)}{" "}
                  {first && x.rank && timing(x.rank.at, first.at)}
                </p>
              ))}
              {missed.length > 0 && <p>Missed by {list(missed.map((x) => x.label))}.</p>}
              {missed.some((x) => x.key !== "signal") && (
                <p>
                  Morning evidence ·{" "}
                  {info?.excluded?.replaceAll("_", " ") ??
                    (info?.primary ? "Primary rank " + String(info.primary) : "No recorded primary rank")}
                  . {info?.swapped.length ? "Replaced for diversity in " + list(info.swapped) + ". " : ""}
                  {reason?.join(" · ")}
                </p>
              )}
              {missed.some((x) => x.key === "signal") && (
                <p>09:45 · {info?.why ?? "Insufficient saved cutoff evidence"}</p>
              )}
            </details>
          );
        })}
      </details>
      <details>
        <summary>
          Daily learning · {learn?.exclusion ? "Excluded" : learn ? "Review complete" : "Awaiting EOD review"}
        </summary>
        {learn?.exclusion && <p>{learn.exclusion}</p>}
        {learn?.at && (
          <p>
            Reviewed {clock(learn.at)} IST. Adaptive rank adjustments require {learn.warmup} qualifying days
            per factor. The 09:45 model records outcomes with fixed weights.
          </p>
        )}
        {!learn && <p>Factor results appear after the daily review.</p>}
        {learn?.factors && factors.length === 0 && <p>No factor met the daily sample requirement.</p>}
        {factors.map(([k, [before, after, count, effect]]) => (
          <p key={k}>
            <b>{k}</b> · {count} qualifying days · daily excess {pct(effect)} · rank shift {before ?? "—"} →{" "}
            {after}
          </p>
        ))}
      </details>
      {closes.length > 0 && (
        <details>
          <summary>Recent closes · {closes.length} sessions</summary>
          <p>
            Closing leaders found in each list. A dash means no confirmed score. Select a session above to
            inspect the misses.
          </p>
          <div className="fc-history">
            <table>
              <thead>
                <tr>
                  <th>Session</th>
                  {Object.values(labels).map((name) => (
                    <th key={name}>{name}</th>
                  ))}
                  <th>Factors changed</th>
                </tr>
              </thead>
              <tbody>
                {closes.map((x) => {
                  const saved = card.safeParse(packet?.cards[x.day]).data;
                  const effects = saved?.learning?.factors;
                  return (
                    <tr key={x.day}>
                      <th scope="row">{x.day}</th>
                      {Object.keys(labels).map((k) => {
                        const listAtClose = k === "signal" ? saved?.signal : x.ranks[k];
                        return (
                          <td key={k}>
                            {listAtClose
                              ? String(listAtClose.names.filter((s) => x.top.includes(s)).length) +
                                "/" +
                                String(listAtClose.names.length)
                              : "—"}
                          </td>
                        );
                      })}
                      <td>
                        {effects && Object.values(effects).every(([a]) => a !== null)
                          ? Object.values(effects).filter(([a, b]) => a !== b).length
                          : "—"}
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        </details>
      )}
    </section>
  );
}
