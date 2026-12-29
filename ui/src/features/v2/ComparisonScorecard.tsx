import { FiveCard } from "./FiveCard";
import { useRef, useState } from "react";
import { z } from "zod";
const str = z.string(),
  n = z.number(),
  t = z.iso.datetime();
const signals = z.record(str, z.object({ at: t, gain: n.gt(-1) }));
const snapshot = z.object({
  day: str,
  phase: str,
  at: t,
  through: t,
  top: str.array(),
  valid: n,
  expected: n,
  excluded: n,
  scans: n,
  ranks: z.record(str, z.object({ names: str.array().length(10), at: t })),
  reasons: z.record(str, str),
  alerts: signals,
  quality: z
    .object({ baseline: z.record(str, str.array()), replay: z.boolean(), priority: signals, watch: signals })
    .nullish(),
  gains: z.record(str, n),
  first: z.record(str, z.object({ at: t, gain: n, rank: n })),
});
const schema = z.object({
  version: z.literal("scorecard-1"),
  current: snapshot.nullable(),
  history: snapshot.array(),
});
type Day = z.infer<typeof snapshot>;
export type ScoreDay = Day;
const columns = ["primary", "continuation", "exhaustion", "adaptive"];
const rows: Record<string, string> = {
  catalyst: "Catalyst size",
  accumulation: "Accumulation",
  rotation: "Sector rotation",
  news: "News impact",
  patterns: "Historical patterns",
  regime: "Market regime",
  intraday: "Intraday alerts",
  hypothesis: "Hypothesis testing",
};
const clock = (s: string) => new Date(s).toLocaleTimeString("en-GB", { timeZone: "Asia/Kolkata" });
const title = (k: string) => rows[k] ?? k.charAt(0).toUpperCase() + k.slice(1);
const pct = (v?: number) => (v === undefined ? "—" : (v * 100).toFixed(2) + "%");
const show = (names: string[]) => names.join(", ") || "None";
const mean = (xs: number[]) => (xs.length ? xs.reduce((a, b) => a + b, 0) / xs.length : undefined);
function stats(d: Day, k: string) {
  const names = k === "intraday" ? Object.keys(d.alerts) : d.ranks[k]?.names;
  if (!names?.length) return;
  const hits = names.filter((s) => d.top.includes(s));
  const gains = names.flatMap((s) => {
    const g = d.gains[s],
      a = d.alerts[s];
    if (g === undefined) return [];
    return [k === "intraday" && a ? (1 + g) / (1 + a.gain) - 1 : g];
  });
  return {
    names,
    hits,
    misses: names.filter((s) => !d.top.includes(s)),
    avg: mean(gains),
    count: gains.length,
  };
}
function when(d: Day, k: string, s: string) {
  if (k === "intraday") return d.alerts[s]?.at;
  return d.ranks[k]?.names.includes(s) ? d.ranks[k].at : undefined;
}
function lead(a?: string, b?: string) {
  if (!a || !b) return "—";
  const seconds = (Date.parse(b) - Date.parse(a)) / 1000;
  if (!seconds) return "Same time";
  const diff = Math.abs(seconds);
  return (
    (diff < 60 ? String(diff) + "s" : (diff / 60).toFixed(1) + " min") + (seconds > 0 ? " earlier" : " later")
  );
}
function Pair({ d, left, right }: { d: Day; left: string; right: string }) {
  const a = stats(d, left),
    b = stats(d, right);
  if (!a || !b || !d.top.length) return null;
  const outside = columns.every((k) => d.ranks[k])
    ? a.hits.filter((s) => columns.every((k) => !d.ranks[k]?.names.includes(s)))
    : null;
  return (
    <div className="pair-analysis">
      <strong>
        {title(left)} vs {title(right)}
      </strong>
      <p>
        Additional leaders · {show(a.hits.filter((s) => !b.hits.includes(s)))}
        <br />
        Leaders missed versus {title(right)} · {show(b.hits.filter((s) => !a.hits.includes(s)))}
        <br />
        Unique against all four · {outside ? show(outside) : "Incomplete baselines"}
      </p>
      <p>
        {title(left)} · {a.hits.length} hits from {a.names.length} ·{" "}
        {left === "intraday" ? "Mean since alert" : "Mean from previous close"} {pct(a.avg)} ({a.count}/
        {a.names.length})<br />
        {title(right)} · {b.hits.length}/10 · Mean from previous close {pct(b.avg)} ({b.count}/10)
      </p>
      <details>
        <summary>
          Outside the top ten · {a.misses.length} vs {b.misses.length}
        </summary>
        <p>
          {title(left)} · {show(a.misses)}
          <br />
          {title(right)} · {show(b.misses)}
        </p>
      </details>
      <p>
        Times in IST use confirmed ranking receipts or the first qualifying alert. A dash means no recorded
        match. Radar time is the first saved top-ten scan start.
      </p>
      <div className="omega-scroll">
        <table>
          <thead>
            <tr>
              {[
                "Leader",
                "Gain",
                title(left),
                title(right),
                "Timing vs ranking",
                "Radar top 10",
                "Timing vs radar",
                "After alert",
              ].map((x) => (
                <th key={x}>{x}</th>
              ))}
            </tr>
          </thead>
          <tbody>
            {d.top.map((s) => {
              const x = when(d, left, s),
                y = when(d, right, s),
                scan = d.first[s],
                alert = d.alerts[s],
                gain = d.gains[s];
              return (
                <tr key={s}>
                  <th>{s}</th>
                  <td data-label="Gain">{pct(gain)}</td>
                  <td data-label={title(left)}>{x ? clock(x) : "—"}</td>
                  <td data-label={title(right)}>{y ? clock(y) : "—"}</td>
                  <td data-label="vs ranking">{lead(x, y)}</td>
                  <td data-label="Radar top 10">{scan ? clock(scan.at) + " · " + pct(scan.gain) : "—"}</td>
                  <td data-label="vs radar">{lead(x, scan?.at)}</td>
                  <td data-label="After alert">
                    {alert && gain != null ? pct((1 + gain) / (1 + alert.gain) - 1) : "—"}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
    </div>
  );
}
function Quality({ d, history }: { d: Day; history: Day[] }) {
  const q = d.quality;
  if (!q) return null;
  const lists = columns.flatMap((k) => d.ranks[k]?.names ?? []);
  const base = Object.values(q.baseline).flat();
  const leaders = (names: string[]) => d.top.filter((s) => names.includes(s));
  const closed = [d, ...history.filter((x) => x.day < d.day)].filter(
    (x) => x.phase === "Final" && x.top.length === 10 && x.quality && !x.quality.replay,
  );
  const progress = closed.reduce(
    (acc, x) => {
      if (!x.quality) return acc;
      const original = new Set(Object.values(x.quality.baseline).flat());
      const updated = new Set(columns.flatMap((k) => x.ranks[k]?.names ?? []));
      acc.extra += x.top.filter((s) => updated.has(s)).length - x.top.filter((s) => original.has(s)).length;
      acc.raw += Object.keys(x.alerts).length;
      acc.kept += Object.keys(x.quality.priority).length;
      acc.before += x.top.filter((s) => x.alerts[s]).length;
      acc.after += x.top.filter((s) => x.quality?.priority[s]).length;
      return acc;
    },
    { extra: 0, raw: 0, kept: 0, before: 0, after: 0 },
  );
  const priority = Object.keys(q.priority);
  const lost = leaders(Object.keys(d.alerts)).filter((s) => !q.priority[s]);
  return (
    <details className="score-overview">
      <summary>
        Signal quality · {new Set(lists).size} distinct picks across {lists.length} slots · {priority.length}{" "}
        confirmed {q.replay ? "(replay)" : ""}
      </summary>
      <p>
        {closed.length ? (
          <>
            Across {closed.length} completed paper sessions · net change in morning leaders {progress.extra} ·
            original alerts {progress.before}/{progress.raw} leaders vs confirmed {progress.after}/
            {progress.kept}. Replays excluded.
          </>
        ) : (
          "Waiting for the first forward close. Replays excluded from progress."
        )}
      </p>
      {base.length > 0 && (
        <p>
          Original → diversified lists · {new Set(base).size} → {new Set(lists).size} distinct picks ·{" "}
          {leaders(base).length} → {leaders(lists).length} leaders. Primary stays fixed. Up to three
          overlapping picks per alternative can change.
        </p>
      )}
      <p>
        {q.replay
          ? "Scan replay · rules evaluated retrospectively. No revised morning picks."
          : "Paper signals · scan times in IST."}{" "}
        Watch requires rising prices since open, unusual volume and estimated turnover ≥ ₹20 lakh.
        Confirmation requires two consecutive qualifying scans, increasing volume and a gain of 2–9% that held
        or rose.
      </p>
      {(
        [
          ["Original alerts", d.alerts],
          ["Early watch", q.watch],
          ["Confirmed", q.priority],
        ] as const
      ).map(([label, signals]) => {
        const entries = Object.entries(signals).sort(([, a], [, b]) => b.at.localeCompare(a.at));
        const names = entries.map(([s]) => s);
        const hits = leaders(names);
        const changes = entries.flatMap(([s, x]) => {
          const gain = d.gains[s];
          return gain == null ? [] : [(1 + gain) / (1 + x.gain) - 1];
        });
        const early = entries
          .filter(([s, x]) => hits.includes(s) && d.first[s] && x.at < d.first[s].at)
          .map(([s]) => s);
        return (
          <details key={label}>
            <summary>
              {label} · {hits.length} leaders in {names.length} signals · {names.length - hits.length} outside
              top ten
            </summary>
            <p>
              {early.length} before radar top ten · {show(early)}
              <br />
              No further gain · {changes.filter((x) => x <= 0).length}/{changes.length} priced · mean after
              signal {pct(mean(changes))}
            </p>
            {entries.map(([s, x]) => (
              <p key={s}>
                <strong>{s}</strong> · {clock(x.at)} IST · {pct(x.gain)} at signal ·{" "}
                {d.gains[s] != null ? pct((1 + d.gains[s]) / (1 + x.gain) - 1) : "—"} since{" "}
                {hits.includes(s) ? "· Top ten" : ""}
              </p>
            ))}
          </details>
        );
      })}
      <p>
        Original leaders without confirmation · {show(lost)}. Watch and confirmation use the first qualifying
        scan times in the stored top 50. Original alerts use delivery to the alert log.
      </p>
    </details>
  );
}
function Overview({ d }: { d: Day }) {
  const ready = columns.every((k) => d.ranks[k]);
  const baseline = d.top.filter((s) => columns.some((k) => when(d, k, s)));
  const extra = d.top.filter(
    (s) => !baseline.includes(s) && Object.keys(rows).some((k) => k !== "intraday" && when(d, k, s)),
  );
  const earlier = d.top.filter((s) => {
    const signal = d.alerts[s],
      scan = d.first[s];
    return signal && scan && signal.at < scan.at;
  });
  const outside = d.top.filter((s) => !baseline.includes(s) && !extra.includes(s) && d.alerts[s]);
  const alerts = stats(d, "intraday");
  return (
    <details className="score-overview">
      <summary>
        {ready ? "Four lists · " + String(baseline.length) + "/10 leaders" : "Lists pending"} · Alerts ·{" "}
        {alerts?.hits.length ?? 0} leaders in {alerts?.names.length ?? 0} alerts
      </summary>
      <div className="od-stats od-returns">
        {columns.map((k) => {
          const v = stats(d, k);
          return (
            <div key={k}>
              <span>{title(k)}</span>
              <strong className={(v?.avg ?? 0) < 0 ? "od-down" : "od-up"}>{pct(v?.avg)}</strong>
              <small>
                {v ? v.names.filter((s) => (d.gains[s] ?? 0) > 0).length : 0}/{v?.count ?? 0} up
              </small>
            </div>
          );
        })}
      </div>
      <p>
        Mean change from the previous close across quoted picks. Mean since alert · {pct(alerts?.avg)} (
        {alerts?.count ?? 0} priced).
      </p>
      {ready && (
        <p>
          Extra leaders from research · {show(extra)}
          <br />
          Found only by alerts · {show(outside)}
        </p>
      )}
      <p>
        {earlier.length} alerts before the first recorded top-ten appearance · {show(earlier)}. Timing is
        measured against radar top-ten entry.
      </p>
    </details>
  );
}
export function ComparisonScorecard({
  value,
  now,
  signalRank,
  learning,
}: {
  value: unknown;
  now: number;
  signalRank?: unknown;
  learning?: unknown;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [compare, setCompare] = useState("primary");
  const [date, setDate] = useState("");
  const [chosen, choose] = useState({ left: "", right: "" });
  const res = schema.safeParse(value);
  if (!res.success) return <p>Comparative scorecard unavailable</p>;
  const { current, history } = res.data;
  const today = new Date(now + 19800000).toISOString().slice(0, 10);
  const d =
    (date ? history.find((h) => h.day === date) : undefined) ??
    (current?.day === today ? current : undefined);
  const scored = !!d && d.top.length === 10;
  const left =
    d && stats(d, chosen.left) ? chosen.left : (Object.keys(rows).find((k) => d && stats(d, k)) ?? "");
  const right = d && stats(d, chosen.right) ? chosen.right : (columns.find((k) => d?.ranks[k]) ?? "");
  return (
    <section className="omega-learning omega-scorecard" aria-label="Comparative scorecard">
      <header>
        <b>Comparative scorecard</b>
        <label>
          Session{" "}
          <select
            value={date}
            onChange={(e) => {
              setDate(e.target.value);
            }}
          >
            <option value="">Today · {today}</option>
            {history.map((h) => (
              <option key={h.day} value={h.day}>
                {h.day} · {h.phase}
              </option>
            ))}
          </select>
        </label>
      </header>
      {!d ? (
        <p>No current session data. Choose a previous close when available.</p>
      ) : (
        <>
          <p>
            <strong>
              {d.phase === "Final" ? "EOD analysis" : d.phase === "Live" ? "Live · provisional" : d.phase}
            </strong>{" "}
            · {clock(d.at)} IST{" "}
            {d.expected > 0 && (
              <>
                {" "}
                · {d.valid}/{d.expected} eligible prices
              </>
            )}{" "}
            {d.scans > 0 && <> · {d.scans} recorded radar scans</>}
          </p>
          <FiveCard
            sessions={current ? [current, ...history] : history}
            day={d}
            value={signalRank}
            progress={learning}
            now={now}
            key={d.day}
          />
          {scored && <Overview d={d} />}
          {scored && <Quality d={d} history={history} />}
          {!date &&
            d.phase !== "Final" &&
            (now - Date.parse(d.at) > 180000 || now - Date.parse(d.through) > 180000) && (
              <p role="alert">Scorecard overdue · last recorded data only</p>
            )}
          <p>
            {scored
              ? "Select a score to compare hits and detection times."
              : "Comparisons start with a confirmed ranking and at least 90% eligible quote coverage."}{" "}
            Alerts are observations.
          </p>
          <label className="od-mobile">
            Compare with{" "}
            <select
              value={compare}
              onChange={(e) => {
                setCompare(e.target.value);
              }}
            >
              {columns.map((k) => (
                <option value={k} key={k}>
                  {title(k)}
                </option>
              ))}
            </select>
          </label>
          <div className="omega-scroll od-matrix">
            <table>
              <thead>
                <tr>
                  <th>Capability</th>
                  {columns.map((k) => (
                    <th key={k} data-current={k === compare}>
                      {title(k)}
                      <p>{d.ranks[k] ? clock(d.ranks[k].at) : "Unconfirmed"}</p>
                    </th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {Object.entries(rows).map(([k, label]) => {
                  const a = stats(d, k);
                  return (
                    <tr key={k}>
                      <th>
                        {label}
                        <p>
                          {d.reasons[k] ??
                            (k === "intraday"
                              ? String(Object.keys(d.alerts).length) + " alerts"
                              : a
                                ? String(a.names.length) + " picks"
                                : "Awaiting confirmation")}
                        </p>
                      </th>
                      {columns.map((c) => {
                        const b = stats(d, c);
                        if (!scored || !a || !b)
                          return (
                            <td key={c} data-current={c === compare}>
                              —
                            </td>
                          );
                        const delta = a.hits.length - b.hits.length;
                        return (
                          <td key={c} data-current={c === compare}>
                            <button
                              type="button"
                              aria-label={label + " vs " + title(c)}
                              data-delta={delta > 0 ? "up" : delta < 0 ? "down" : "even"}
                              aria-haspopup="dialog"
                              onClick={() => {
                                choose({ left: k, right: c });
                                if (dialog.current?.showModal) dialog.current.showModal();
                                else dialog.current?.setAttribute("open", "");
                              }}
                            >
                              {a.hits.length} vs {b.hits.length}{" "}
                              <small>
                                ({delta > 0 ? "+" : ""}
                                {delta})
                              </small>
                            </button>
                          </td>
                        );
                      })}
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
          <p>
            {d.excluded} alerts outside the eligible universe ·{" "}
            {d.phase === "Final"
              ? "Official closing leaders"
              : "Automatic refresh · provisional until reconciliation"}
          </p>
          {scored && (
            <dialog ref={dialog} aria-label="Stock comparison" className="od-dialog">
              <form method="dialog">
                <button type="submit">Close</button>
              </form>
              <Pair d={d} left={left} right={right} />
            </dialog>
          )}
        </>
      )}
    </section>
  );
}
