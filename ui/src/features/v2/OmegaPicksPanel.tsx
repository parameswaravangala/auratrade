import { Link } from "@tanstack/react-router";
import { useInstrumentIds, useMe } from "@/api/queries";
import { LivePrice } from "@/features/realtime/TodayChange";
import { useInstrumentInterest } from "@/features/realtime/realtime-context";
import { istDate } from "@/lib/time";
import { useNow } from "@/features/paper/account";
import { useTrackB } from "./administration-api";

const WHY: Record<string, string> = {
  MISSED: "Omega made no forecast before 09:00, so there are no picks for this session.",
  UNAVAILABLE: "Omega could not make a forecast for this session.",
};

/** Omega's frozen 09:00 list with live prices (ADR 0090). Research: nothing here can place an order. */
export function OmegaPicksPanel() {
  const owner = useMe().data?.role === "OWNER";
  return owner ? <Picks /> : null;
}

function Picks() {
  const q = useTrackB();
  const now = useNow(60_000);
  const latest = q.data?.forecasts[0];
  const picks = latest?.picks ?? [];
  const ids = useInstrumentIds(picks);
  useInstrumentInterest([...ids.values()]);
  if (!q.data) return null;
  const isToday = latest?.session === istDate(now);
  return (
    <section className="or-panel or-compare" aria-label="Omega top 10">
      <header>
        <b>Omega top 10 {latest ? (isToday ? "for today" : `for ${latest.session}`) : ""}</b>
        <span className="or-panel-note">Frozen by 09:00 IST · research only, not validated</span>
      </header>
      {!latest && <p className="or-panel-note">No forecast has been received from Omega yet.</p>}
      {latest && picks.length === 0 && (
        <p className="or-panel-note">{WHY[latest.status] ?? `No picks: ${latest.reason}`}</p>
      )}
      {latest && !isToday && picks.length > 0 && (
        <p className="or-panel-note">
          This is an earlier list. &ldquo;Today&rdquo; is the current session, not the day it was made for.
        </p>
      )}
      {latest && picks.length > 0 && (
        <table aria-label="Omega picks">
          <thead>
            <tr>
              <th>Rank</th>
              <th>Share</th>
              <th>Live price · today</th>
              {latest.top.length > 0 && <th>In the actual top 10</th>}
            </tr>
          </thead>
          <tbody>
            {picks.map((symbol, i) => (
              <tr key={symbol}>
                <td>{i + 1}</td>
                <td>
                  <Link to="/v2/stocks/$symbol" params={{ symbol }}>
                    {symbol}
                  </Link>
                </td>
                <td>
                  <LivePrice instrumentId={ids.get(symbol)} />
                </td>
                {latest.top.length > 0 && <td>{latest.top.includes(symbol) ? "yes" : "no"}</td>}
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {latest && latest.top.length > 0 && (
        <p className="or-compare-summary">
          Actual top 10: {latest.top.join(", ")}
          {latest.hits !== null && ` · ${String(latest.hits)} of 10 picked`}
        </p>
      )}
      {latest && !latest.provenInTime && picks.length > 0 && (
        <p className="or-compare-summary">This server did not have the list by 09:00, so it is not proven.</p>
      )}
    </section>
  );
}
