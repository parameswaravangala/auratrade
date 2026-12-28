import { ComparisonScorecard } from "./ComparisonScorecard";
import { ResearchLab } from "./ResearchLab";
import { MorningBrief } from "./MorningBrief";
import { LearningProgress } from "./LearningProgress";
import { useMemo, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { snapshot } from "./market-radar-schema";
import { useMe } from "@/api/queries";
import { useNow } from "@/features/paper/account";
import "./market-radar.css";

const pct = (n: number) => (n > 0 ? "+" : "") + n.toFixed(2) + "%";
export function MarketRadar() {
  const owner = useMe().data?.role === "OWNER";
  const { data, isError } = useQuery({
    queryKey: ["omega", "market-radar"],
    enabled: owner,
    retry: false,
    refetchInterval: 30000,
    queryFn: async ({ signal }) => {
      const res = await fetch("/omega-local/radar", { signal, cache: "no-store" });
      if (!res.ok) throw Error("No observer");
      return snapshot.parse(await res.json());
    },
  });
  const [filter, setFilter] = useState("");
  const now = useNow();
  const rows = useMemo(
    () =>
      data?.rows.filter((r) =>
        (r.symbol + " " + (r.sector ?? "")).toLowerCase().includes(filter.toLowerCase().trim()),
      ) ?? [],
    [data, filter],
  );
  if (!owner) return null;
  if (isError || !data)
    return (
      <p className="ln-note">
        {isError ? "Market radar unavailable. Check the local observer." : "Checking market radar…"}
      </p>
    );
  const age = Number(now) - Date.parse(data.at);
  const stale = age > 180000 || age < 0;
  const recent = data.review;
  return (
    <section className="omega-market" aria-label="Omega market radar">
      <header>
        <b>Market radar</b>
        <span>
          {stale ? "Stale snapshot" : data.state} ·{" "}
          {new Date(data.at).toLocaleString("en-IN", { timeZone: "Asia/Kolkata" })} IST
        </span>
      </header>
      <p>
        Morning forecast · {data.forecast}{" "}
        {data.expected > 0 && " · " + String(data.valid) + " / " + String(data.expected) + " quotes"} ·
        Research only
      </p>
      {(stale || data.alerts.length > 0) && (
        <p role="alert">
          {stale ? "Observer overdue. " : ""}
          {data.alerts.join(" · ")}
        </p>
      )}
      <MorningBrief value={data.learning} now={Number(now)} />
      {data.rows.length > 0 && !stale && (
        <>
          <input
            placeholder="Search symbol or sector"
            aria-label="Search symbol or sector"
            value={filter}
            onChange={(e) => {
              setFilter(e.target.value);
            }}
          />
          <p>
            Largest moves since the previous close. Volume compares today so far with the full prior session.
            Raw prices may reflect corporate actions.
          </p>
          <div className="omega-scroll">
            <table>
              <thead>
                <tr>
                  {["Symbol", "Last", "Change", "Gap", "Since open", "Volume", "Sector", "Recent filing"].map(
                    (t) => (
                      <th key={t}>{t}</th>
                    ),
                  )}
                </tr>
              </thead>
              <tbody>
                {rows.slice(0, 50).map((r) => (
                  <tr key={r.symbol}>
                    <td>
                      {r.symbol}
                      {r.at_high ? " · high" : ""}
                    </td>
                    <td>{r.price.toFixed(2)}</td>
                    <td>{pct(r.change)}</td>
                    <td>{pct(r.gap)}</td>
                    <td>{pct(r.since_open)}</td>
                    <td>{r.volume_ratio === null ? "—" : r.volume_ratio.toFixed(2) + "×"}</td>
                    <td>{r.sector || "—"}</td>
                    <td>{r.headline || "—"}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <p>
            {Math.min(rows.length, 50)} of {rows.length} matches
          </p>
        </>
      )}
      {recent.length > 0 && (
        <details>
          <summary>
            Latest scored close · {recent[0]?.day} · {recent.filter((r) => r.reason === "Selected").length} of{" "}
            {recent.length} selected
          </summary>
          <div className="omega-scroll">
            <table>
              <thead>
                <tr>
                  <th>Symbol</th>
                  <th>Close change</th>
                  <th>Forecast rank</th>
                  <th>Result</th>
                </tr>
              </thead>
              <tbody>
                {recent.map((r) => (
                  <tr key={r.symbol}>
                    <td>{r.symbol}</td>
                    <td>{pct(r.gain)}</td>
                    <td>{r.rank ?? "—"}</td>
                    <td>{r.reason}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </details>
      )}
      {data.experiment && (
        <p>
          Experimental rankings · {data.experiment.paired} paired sessions{" "}
          {Object.entries(data.experiment.mean_hits).map(
            ([k, v]) => " · " + k + " " + String(v) + " hits/10",
          )}
        </p>
      )}
      <ComparisonScorecard value={data.scorecard} now={Number(now)} />
      <ResearchLab value={data.lab} now={Number(now)} />
      <LearningProgress value={data.learning} now={Number(now)} />
    </section>
  );
}
