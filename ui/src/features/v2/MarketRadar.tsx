import { SignalRank } from "./SignalRank";
import { Momentum } from "./Momentum";
import { Profit } from "./Profit";
import { Discovery } from "./Discovery";
import { Dual } from "./Dual";
import { Execution } from "./Execution";
import { Specialists } from "./Specialists";
import { PhaseSix } from "./PhaseSix";
import { PhaseFive } from "./PhaseFive";
import { PhaseFour } from "./PhaseFour";
import { PhaseThree } from "./PhaseThree";
import { PredictionProgress } from "./PredictionProgress";
import { EarlySignals } from "./EarlySignals";
import { Backtest } from "./Backtest";
import { PredictionIntelligence } from "./PredictionIntelligence";
import {
  History,
  Brain,
  Newspaper,
  ListOrdered,
  Activity,
  Columns3,
  FlaskConical,
  GraduationCap,
  ChevronDown,
} from "lucide-react";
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
const views = [
  ["Briefing", Newspaper],
  ["Rankings", ListOrdered],
  ["Movers", Activity],
  ["Scorecard", Columns3],
  ["Intelligence", Brain],
  ["Backtest", History],
  ["Research", FlaskConical],
  ["Learning", GraduationCap],
] as const;
type View = (typeof views)[number][0];
const forecastLabel: Record<string, string> = {
  ABSENT: "Awaiting forecast",
  PUBLISHED: "Forecast published",
  MISSED: "Forecast missed",
  UNCONFIRMED: "Forecast unconfirmed",
  DEGRADED: "Partial forecast",
  UNAVAILABLE: "Forecast unavailable",
};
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
  const [chosen, choose] = useState<View | null>(null);
  const [folded, fold] = useState(false);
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
  const ist = new Date(Number(now) + 19800000).toISOString().slice(11, 16);
  const section =
    chosen ??
    (data.rows.length
      ? "Movers"
      : ist >= "15:30"
        ? "Scorecard"
        : data.forecast === "PUBLISHED"
          ? "Rankings"
          : "Briefing");
  return (
    <section className="omega-market" aria-label="Omega market radar">
      <div className="od-bar">
        <button
          type="button"
          className="od-fold"
          aria-expanded={!folded}
          aria-controls="omega-panels"
          onClick={() => {
            fold(!folded);
          }}
        >
          <ChevronDown size={17} />
          <strong>Omega</strong>
          <span>Research only</span>
        </button>
        <span className="od-phase" data-issue={stale || data.alerts.length > 0}>
          {stale
            ? "Stale snapshot"
            : data.state === "Outside session"
              ? ist < "09:15"
                ? "Before open"
                : "Outside session"
              : data.state}
        </span>
        <span className="od-state">{forecastLabel[data.forecast] ?? data.forecast}</span>
        <time dateTime={data.at}>
          {new Date(data.at).toLocaleString("en-GB", {
            timeZone: "Asia/Kolkata",
            day: "numeric",
            month: "short",
            hour: "2-digit",
            minute: "2-digit",
            second: "2-digit",
          })}{" "}
          IST
        </time>
      </div>
      {(stale || data.alerts.length > 0) && (
        <p role="alert">
          {stale ? "Observer overdue. " : ""}
          {data.alerts
            .map((a) =>
              a === "Close review unavailable"
                ? "Latest close missing from radar. Check Learning for prior sessions."
                : a === "Incomplete quote coverage"
                  ? String(data.expected - data.valid) + " quotes missing or stale"
                  : a,
            )
            .join(" · ")}
        </p>
      )}
      <div id="omega-panels" hidden={folded}>
        <nav aria-label="Omega views" className="od-views">
          {views.map(([label, Icon]) => (
            <button
              key={label}
              type="button"
              aria-pressed={section === label}
              onClick={() => {
                choose(label);
              }}
            >
              <Icon size={16} aria-hidden />
              {label}
            </button>
          ))}
        </nav>
        <div className="od-body" data-view={section} key={section}>
          {(section === "Intelligence" || section === "Backtest" || section === "Scorecard") && (
            <>
              <Profit backtest={section === "Backtest"} now={Number(now)} />
              <Discovery backtest={section === "Backtest"} now={Number(now)} />
              <Dual backtest={section === "Backtest"} now={Number(now)} />
              <Execution backtest={section === "Backtest"} now={Number(now)} />
              <Specialists backtest={section === "Backtest"} now={Number(now)} />
              <PhaseSix backtest={section === "Backtest"} now={Number(now)} />
              <PhaseFive backtest={section === "Backtest"} now={Number(now)} />
              {section === "Backtest" && <PhaseFour />}
              <PhaseThree value={data.phase3} now={Number(now)} expanded={section === "Backtest"} />
              <Momentum value={data.momentum} now={Number(now)} />
            </>
          )}
          {(section === "Scorecard" || section === "Intelligence") && (
            <PredictionProgress value={data.signalRank} now={Number(now)} />
          )}
          {section === "Rankings" && <SignalRank value={data.signalRank} now={Number(now)} />}
          {(section === "Briefing" || section === "Rankings") && (
            <MorningBrief view={section} value={data.learning} now={Number(now)} />
          )}
          {section === "Movers" && (
            <>
              <header>
                <b>Live movers</b>
                <span>
                  {data.expected
                    ? String(data.valid) + " of " + String(data.expected) + " quotes"
                    : "09:15–15:30 IST"}
                </span>
              </header>
              {!data.rows.length && !stale && (
                <p className="od-wait">
                  No live quotes in this snapshot. The rankings and previous close are available in their own
                  views.
                </p>
              )}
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
                    Change is measured from the previous close. Volume is relative to the full prior session.
                    Corporate actions can affect prices.
                  </p>
                  <div className="omega-scroll">
                    <table>
                      <thead>
                        <tr>
                          {[
                            "Symbol",
                            "Last",
                            "Change",
                            "Gap",
                            "Since open",
                            "Volume",
                            "Sector",
                            "Recent filing",
                          ].map((t) => (
                            <th key={t}>{t}</th>
                          ))}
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
                            <td className={r.change >= 0 ? "od-up" : "od-down"}>{pct(r.change)}</td>
                            <td>{pct(r.gap)}</td>
                            <td>{pct(r.since_open)}</td>
                            <td>{r.volume_ratio === null ? "—" : r.volume_ratio.toFixed(2) + "×"}</td>
                            <td>{r.sector || "—"}</td>
                            <td>
                              {r.headline ? (
                                <details>
                                  <summary>Filing</summary>
                                  {r.headline}
                                </details>
                              ) : (
                                "—"
                              )}
                            </td>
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
            </>
          )}
          {section === "Learning" && (
            <>
              <LearningProgress value={data.learning} now={Number(now)} />
              {recent.length > 0 && (
                <details>
                  <summary>
                    Latest scored close · {recent[0]?.day} ·{" "}
                    {recent.filter((r) => r.reason === "Selected").length} of {recent.length} selected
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
              {data.experiment && data.experiment.paired > 0 && (
                <p>
                  Experimental rankings · {data.experiment.paired} paired sessions{" "}
                  {Object.entries(data.experiment.mean_hits).map(
                    ([k, v]) => " · " + k + " " + String(v) + " hits/10",
                  )}
                </p>
              )}
            </>
          )}
          {section === "Scorecard" && (
            <ComparisonScorecard
              signalRank={data.signalRank}
              learning={data.learning}
              value={data.scorecard}
              now={Number(now)}
            />
          )}
          {section === "Intelligence" && (
            <>
              <EarlySignals value={data.pulse} now={Number(now)} />
              <PredictionIntelligence
                value={data.intelligence}
                comparison={data.scorecard}
                now={Number(now)}
              />
            </>
          )}
          {section === "Backtest" && <Backtest />}
          {section === "Research" && <ResearchLab value={data.lab} now={Number(now)} />}
        </div>
      </div>
    </section>
  );
}
