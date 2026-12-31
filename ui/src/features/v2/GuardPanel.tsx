import { RecheckPanel } from "./RecheckPanel";
import { OrdinaryPanel } from "./OrdinaryPanel";
import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { z } from "zod";
const n = z.number(),
  s = z.string(),
  opt = n.nullable();
const row = z.object({
  name: s,
  days: n,
  active: n,
  calls: n,
  trades: n,
  wins: n,
  accuracy: opt,
  positive: opt,
  net: n,
  roi: opt,
  stress: n,
  median: opt,
  medianDay: opt,
  factor: opt,
  predicted: opt,
  brier: opt,
  weekly: opt,
  monthly: opt,
  drawdown: n,
  failed: z.array(s),
  removed: z.array(s),
  blocks: z.array(n),
});
const study = z.object({
  start: s,
  end: s,
  candidates: n,
  common: z.array(s),
  additionalDays: z.array(z.object({ day: s, wins: n, calls: n, net: n })).optional(),
  sizedDates: z.array(s).optional(),
  windows: z.record(s, z.array(row)),
});
const live = z.object({
  at: s,
  first: s,
  status: s,
  eligible: n,
  picks: z.array(z.object({ symbol: s, prob: n, loss: n, cash: n, rev: n, down: n, adverse: n })),
  last: z.object({ day: s, net: n, priced: n, calls: n }).nullable(),
});
function useReport<T>(name: string, schema: z.ZodType<T>) {
  return useQuery({
    queryKey: ["guard", name],
    retry: false,
    refetchInterval: name.endsWith("live") ? 15000 : 300000,
    queryFn: async ({ signal }) => {
      const r = await fetch(
        name === "recheck-live"
          ? "/recheck-live.json"
          : name === "ordinary-live"
            ? "/ordinary-live.json"
            : name === "opportunity-live"
              ? "/opportunity-live.json"
              : name === "opportunity"
                ? "/opportunity-study.json"
                : "/guard-" + name + ".json",
        {
          signal,
          cache: "no-store",
        },
      );
      if (!r.ok) throw Error("Unavailable");
      return schema.parse(await r.json());
    },
  });
}
const pct = (v: number | null) => (v == null ? "—" : v.toFixed(2) + "%");
const money = (v: number | null) =>
  v == null ? "—" : "₹" + v.toLocaleString("en-IN", { maximumFractionDigits: 2 });
export function Comparison({ data }: { data: z.infer<typeof study> }) {
  const [period, setPeriod] = useState("Own best 3 excluded");
  const rows = data.windows[period] ?? [];
  const sized = rows.find((r) => r.name === "Sized + exit");
  const all = data.windows["All sessions"]?.find((r) => r.name === "Sized + exit");
  return (
    <>
      {!data.sizedDates && sized && all && (
        <p role="status">
          <strong>{all.failed.length ? "Not certified" : "Research checks passed"} · sized + exit</strong> ·{" "}
          {money(sized.net)} in this view · {all.trades} priced trades in {all.active} active days across the
          full study. {all.failed.join(" · ")}
        </p>
      )}
      <label>
        Comparison{" "}
        <select
          value={period}
          onChange={(e) => {
            setPeriod(e.target.value);
          }}
        >
          {Object.keys(data.windows).map((k) => (
            <option key={k}>{k}</option>
          ))}
        </select>
      </label>
      <p>
        {data.start} – {data.end} · {data.candidates.toLocaleString()} eligible stock observations ·{" "}
        {rows[0]?.days} sessions shown
      </p>
      {period === "Guarded best 3 excluded" && <p>Removed for every model · {data.common.join(", ")}</p>}
      {period === "Sized best 3 excluded" && <p>Removed for every model · {data.sizedDates?.join(", ")}</p>}
      <div className="p5-table" style={{ overflow: "auto" }}>
        <table>
          <thead>
            <tr>
              {[
                "Strategy",
                "Net",
                "On capital",
                "Win rate",
                "Priced / calls",
                "Active days",
                "Positive days",
                "Extra 20 bp",
                "Drawdown",
              ].map((h) => (
                <th key={h}>{h}</th>
              ))}
            </tr>
          </thead>
          <tbody>
            {rows.map((r) => (
              <tr key={r.name} data-featured={r.name === "Sized + exit" || r.name === "Frozen Guarded"}>
                <td>{r.name}</td>
                <td>{money(r.net)}</td>
                <td>{pct(r.roi)}</td>
                <td>
                  {r.wins}/{r.trades} · {pct(r.accuracy)}
                </td>
                <td>
                  {r.trades}/{r.calls}
                </td>
                <td>{r.active}</td>
                <td>{pct(r.positive)}</td>
                <td>{money(r.stress)}</td>
                <td>{money(r.drawdown)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <p>
        Win rate counts profitable fills after estimated costs. Return uses cumulative entry capital.
        Exclusions remove whole sessions by net rupees.{" "}
        {!data.sizedDates && "Both confirmation tests enter at 09:21."}
      </p>
      <details>
        <summary>Reliability and failed checks</summary>
        <p>
          The final 200 used frozen weights. Research choices were revised after viewing this archive. Forward
          validation is still required.
        </p>
        {rows.map((r) => (
          <details key={r.name}>
            <summary>
              {r.name} · {r.failed.length} full-study checks failed
            </summary>
            <p>
              Selected period · predicted win {pct(r.predicted)} · Brier {r.brier?.toFixed(3) ?? "—"} · profit
              factor {r.factor?.toFixed(2) ?? "—"} · median trade {money(r.median)} · median active day{" "}
              {money(r.medianDay)} · positive weeks {pct(r.weekly)} · positive months {pct(r.monthly)}
            </p>
            <p>
              Full study · best days {r.removed.join(", ")} · stressed net per 200 sessions{" "}
              {r.blocks.map(money).join(" / ")}
            </p>
            <p>{r.failed.join(" · ")}</p>
          </details>
        ))}
      </details>
    </>
  );
}
export function Opportunities({ data }: { data: z.infer<typeof study> }) {
  const full = data.windows["All sessions"] ?? [];
  const base = full.find((r) => r.name === "Sized + exit");
  const focus = full.find((r) => r.name === "Pooled market context");
  const trimmed = data.windows["Own best 3 excluded"]?.find((r) => r.name === "Pooled market context");
  const retained = data.additionalDays?.filter((d) => !focus?.removed.includes(d.day));
  const increment = retained?.reduce((sum, d) => sum + d.net, 0) ?? 0;
  const extra = full.filter((r) => r.name !== "Sized + exit" && r.name !== "Frozen Guarded");
  if (!base || !extra.length) return <p>Opportunity comparison incomplete</p>;
  return (
    <>
      {focus && trimmed && (
        <>
          <p>
            <strong>
              Pooled market context · {focus.wins - base.wins} additional wins in {focus.trades - base.trades}{" "}
              extra fills
            </strong>{" "}
            · {money(trimmed.net)} after removing the three best days · {money(trimmed.stress)} with another
            20 bp of costs on the remaining trades.
          </p>
          {retained && (
            <p>
              Same dates for both portfolios · excluding the expanded model’s best three leaves{" "}
              {money(trimmed.net - increment)} for Sized + exit and {money(trimmed.net)} with the expansion.
              Extra wins remaining · {retained.reduce((sum, d) => sum + d.wins, 0)}. Net change ·{" "}
              {money(increment)}.
            </p>
          )}
          <details>
            <summary>Where the extra trades came from · {data.additionalDays?.length} days</summary>
            <p>
              On idle mornings, this model compares opening breadth and volume with prior sessions and pools
              up to five separate calibration periods. All additions remain paper only.
            </p>
            {data.additionalDays?.map((d) => (
              <p key={d.day}>
                {d.day} · {d.wins}/{d.calls} profitable · {money(d.net)}
              </p>
            ))}
            <p>
              Best dates removed from the combined result · {focus.removed.join(", ")}. Failed full-study
              checks · {focus.failed.join(", ")}
            </p>
          </details>
        </>
      )}
      <p role="status">
        {extra.every((r) => r.failed.length > 0) ? "No expansion certified" : "Review research checks"} · Each
        model keeps every sized trade and can only add positions on idle days. The same risk limits apply.
      </p>
      <div className="p5-table" style={{ overflow: "auto" }}>
        <table>
          <thead>
            <tr>
              {[
                "Independent test",
                "Extra wins / fills",
                "Extra net",
                "Net excluding own best 3",
                "Extra net at +20 bp",
              ].map((h) => (
                <th key={h}>{h}</th>
              ))}
            </tr>
          </thead>
          <tbody>
            {extra.map((r) => (
              <tr key={r.name}>
                <td>{r.name}</td>
                <td>
                  {r.wins - base.wins} / {r.trades - base.trades}
                </td>
                <td>{money(r.net - base.net)}</td>
                <td>
                  {money(data.windows["Own best 3 excluded"]?.find((a) => a.name === r.name)?.net ?? null)}
                </td>
                <td>{money(r.stress - base.stress)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <p>
        Extra results use all 1,000 dates against Sized + exit. The exclusion column shows combined net. Tests
        may overlap, so their wins cannot be added together.
      </p>
      <details>
        <summary>Compare dates, risk and accuracy</summary>
        <Comparison data={data} />
      </details>
    </>
  );
}
function Expansion() {
  const q = useReport("opportunity", study);
  return (
    <details open>
      <summary>Additional 09:18 opportunities · paper research</summary>
      {q.data ? (
        <Opportunities data={q.data} />
      ) : (
        <p>{q.isError ? "Opportunity report unavailable" : "Loading opportunities…"}</p>
      )}
    </details>
  );
}
function Study() {
  const q = useReport("study", study);
  return q.data ? (
    <Comparison data={q.data} />
  ) : (
    <p>{q.isError ? "Comparison unavailable" : "Loading comparison…"}</p>
  );
}
export function Forward({ data, now }: { data: z.infer<typeof live>; now: number }) {
  const age = now - Date.parse(data.at);
  if (!Number.isFinite(age) || age > 100000 || age < -5000) return <p role="status">Stale paper observer</p>;
  return (
    <>
      <p>
        {data.status} · tracking from {data.first} · {data.eligible} eligible
      </p>
      {data.picks.map((p) => (
        <p key={p.symbol}>
          {p.symbol} · {money(p.cash)} limit · win {pct(100 * p.prob)} · independent loss {pct(100 * p.loss)}{" "}
          · reversal {pct(100 * p.rev)} · expected downside {pct(p.down)} · sampled adverse move{" "}
          {pct(p.adverse)}
        </p>
      ))}
      {data.last && (
        <p>
          Latest review {data.last.day} · {data.last.priced}/{data.last.calls} priced · {money(data.last.net)}{" "}
          net
        </p>
      )}
    </>
  );
}
function RecheckMonitor({ now }: { now: number }) {
  const q = useReport("recheck-live", live);
  return (
    <details open>
      <summary>After 09:35 · paper observer</summary>
      {q.data ? (
        <Forward data={q.data} now={now} />
      ) : (
        <p>{q.isError ? "Later observer unavailable" : "Loading later checks…"}</p>
      )}
    </details>
  );
}
function OrdinaryMonitor({ now }: { now: number }) {
  const q = useReport("ordinary-live", live);
  return (
    <details open>
      <summary>09:25 and 09:35 · ordinary-day paper checks</summary>
      {q.data ? (
        <Forward data={q.data} now={now} />
      ) : (
        <p>{q.isError ? "Ordinary-day observer unavailable" : "Loading observer…"}</p>
      )}
    </details>
  );
}
function ExtraMonitor({ now }: { now: number }) {
  const q = useReport("opportunity-live", live);
  return (
    <details>
      <summary>Extra opportunities on idle days · paper only</summary>
      {q.data ? (
        <Forward data={q.data} now={now} />
      ) : (
        <p>{q.isError ? "Additional observer unavailable" : "Loading observer…"}</p>
      )}
    </details>
  );
}
function Monitor({ now }: { now: number }) {
  const q = useReport("live", live);
  return q.data ? (
    <Forward data={q.data} now={now} />
  ) : (
    <p>{q.isError ? "Paper observer unavailable" : "Loading observer…"}</p>
  );
}
export function GuardPanel({ backtest, now }: { backtest: boolean; now: number }) {
  return (
    <details open>
      <summary>09:18 Guarded comparison · paper only</summary>
      {backtest ? (
        <>
          <RecheckPanel />
          <OrdinaryPanel />
          <Expansion />
          <Study />
        </>
      ) : (
        <>
          <Monitor now={now} />
          <ExtraMonitor now={now} />
          <OrdinaryMonitor now={now} />
          <RecheckMonitor now={now} />
        </>
      )}
    </details>
  );
}
