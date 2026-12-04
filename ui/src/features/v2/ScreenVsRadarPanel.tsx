import { useState } from "react";
import { Link } from "@tanstack/react-router";
import { usePaperAccounts, useScreenVsRadar, useScreens } from "@/api/queries";
import { num, patternLabel } from "./patterns";

/** The Radar's name when an account takes its entries from it (paperbroker.RadarEntries). */
export const RADAR_SOURCE = "discovery-radar";

/**
 * A screen's shortlist next to the Radar's top shares for the same stored session, so the owner can
 * see what each approach would buy and which paper account follows which. Read-only.
 */
export function ScreenVsRadarPanel() {
  const screens = useScreens();
  const accounts = usePaperAccounts();
  const [screen, setScreen] = useState("relative-strength-leaders");
  const cmp = useScreenVsRadar(screen);

  const usedBy = (name: string) =>
    (accounts.data ?? [])
      .filter((a) => a.active && a.screen === name)
      .map((a) => a.name)
      .join(", ");
  const screenUsers = usedBy(screen);
  const radarUsers = usedBy(RADAR_SOURCE);

  return (
    <section className="or-panel or-compare" aria-label="Screen vs Radar">
      <header>
        <b>Screen vs Radar</b>
        {cmp.data && <span className="or-panel-note">session {cmp.data.session}</span>}
        <label className="or-compare-pick">
          <span>Screen</span>
          <select
            value={screen}
            onChange={(e) => {
              setScreen(e.target.value);
            }}
          >
            {(screens.data ?? [{ name: screen, description: "", lookback: 0 }]).map((s) => (
              <option key={s.name} value={s.name}>
                {s.name}
              </option>
            ))}
          </select>
        </label>
      </header>
      {cmp.isPending && <p className="or-panel-note">Running the screen for the stored session…</p>}
      {cmp.isError && <p className="or-panel-note">Comparison unavailable: {cmp.error.message}</p>}
      {cmp.data && (
        <>
          <p className="or-compare-summary">
            <b>
              {cmp.data.overlap} of {cmp.data.screenPicks.length}
            </b>{" "}
            screen picks are also in the Radar's top {cmp.data.radarTop.length}. {cmp.data.radarQualified}{" "}
            shares qualify on the Radar.
          </p>
          <div className="or-compare-grid">
            <div>
              <h4>
                Screen: {cmp.data.screen}
                <small>{screenUsers ? `followed by ${screenUsers}` : "no paper account follows it"}</small>
              </h4>
              <table aria-label="Screen picks">
                <thead>
                  <tr>
                    <th>#</th>
                    <th>Share</th>
                    <th>Why</th>
                    <th>On Radar</th>
                  </tr>
                </thead>
                <tbody>
                  {cmp.data.screenPicks.map((p) => (
                    <tr
                      key={p.symbol}
                      className={
                        p.radarRank != null && p.radarRank <= cmp.data.radarTop.length ? "both" : undefined
                      }
                    >
                      <td>{p.rank}</td>
                      <td>
                        <Link to="/v2/stocks/$symbol" params={{ symbol: p.symbol }}>
                          {p.symbol}
                        </Link>
                      </td>
                      <td>{p.reason}</td>
                      <td>
                        {p.radarRank == null ? "not ranked" : `#${p.radarRank} (${num(p.radarScore, 1)})`}
                      </td>
                    </tr>
                  ))}
                  {cmp.data.screenPicks.length === 0 && (
                    <tr>
                      <td colSpan={4}>The screen matched no share this session.</td>
                    </tr>
                  )}
                </tbody>
              </table>
            </div>
            <div>
              <h4>
                Radar top {cmp.data.radarTop.length}
                <small>{radarUsers ? `followed by ${radarUsers}` : "no paper account follows it"}</small>
              </h4>
              <table aria-label="Radar top shares">
                <thead>
                  <tr>
                    <th>#</th>
                    <th>Share</th>
                    <th>Score</th>
                    <th>Tags</th>
                    <th>On screen</th>
                  </tr>
                </thead>
                <tbody>
                  {cmp.data.radarTop.map((p) => (
                    <tr key={p.symbol} className={p.screenRank != null ? "both" : undefined}>
                      <td>{p.rank}</td>
                      <td>
                        <Link to="/v2/stocks/$symbol" params={{ symbol: p.symbol }}>
                          {p.symbol}
                        </Link>
                      </td>
                      <td>{num(p.score, 1)}</td>
                      <td>{p.tags.map(patternLabel).join(", ")}</td>
                      <td>{p.screenRank == null ? "—" : `#${p.screenRank}`}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </div>
          <small className="or-panel-note">
            The screen has backtest evidence (ADR 0022, 0023); the Radar as a portfolio has none yet. Research
            candidates, not trade approvals.
          </small>
        </>
      )}
    </section>
  );
}
