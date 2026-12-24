import { Link } from "@tanstack/react-router";
import type { z } from "zod";
import { useInstrumentIds, useMe } from "@/api/queries";
import { useNow } from "@/features/paper/account";
import { LivePrice } from "@/features/realtime/TodayChange";
import { useInstrumentInterest } from "@/features/realtime/realtime-context";
import { istDate, istHm } from "@/lib/time";
import { type TrackBView, useTrackB } from "./administration-api";

type View = z.infer<typeof TrackBView>;

/** Omega's one list on the Radar: its ranking among shares with notable news. Research; it places no order. */
export function OmegaNewsPicksPanel() {
  const owner = useMe().data?.role === "OWNER";
  return owner ? <Loaded /> : null;
}

function Loaded() {
  const q = useTrackB();
  return q.data ? <Picks view={q.data} /> : null;
}

/** Hits of both lists in every session that has a result for both. */
function compared(view: View) {
  return (view.newsPicks ?? []).flatMap((list) => {
    const official = view.forecasts.find((f) => f.session === list.session);
    if (!official || official.top.length === 0 || official.picks.length === 0) return [];
    const hits = (symbols: string[]) => symbols.filter((s) => official.top.includes(s)).length;
    return [
      { session: list.session, news: hits(list.picks.map((p) => p.symbol)), official: hits(official.picks) },
    ];
  });
}

function Picks({ view }: { view: View }) {
  const now = useNow(60_000);
  const list = view.newsPicks?.[0];
  const ids = useInstrumentIds(list?.picks.map((p) => p.symbol) ?? []);
  useInstrumentInterest([...ids.values()]);
  const isToday = list?.session === istDate(now);
  const top = view.forecasts.find((f) => f.session === list?.session)?.top ?? [];
  const results = compared(view);
  const total = (key: "news" | "official") => results.reduce((sum, r) => sum + r[key], 0);
  return (
    <section className="or-panel or-compare" aria-label="OMEGA recommendations">
      <header>
        <b>OMEGA recommendations {list ? (isToday ? "for today" : `for ${list.session}`) : ""}</b>
        <span className="or-panel-note">Experiment · not validated · no orders</span>
      </header>
      <p className="or-panel-note">
        Shares with notable news come first, in the order of OMEGA&apos;s own ranking. The ranking alone fills
        any places left.
      </p>
      {!list && <p className="or-panel-note">No recommendations have been received from OMEGA yet.</p>}
      {list && (
        <p className="or-panel-note">
          Fixed by OMEGA at {istHm(new Date(list.madeAt))} IST.
          {!list.provenInTime &&
            ` AuraTrade received it at ${istHm(new Date(list.receivedAt))} IST, after 09:00, so only OMEGA's own record shows it was in time.`}
        </p>
      )}
      {list && !isToday && (
        <p className="or-panel-note">This is an earlier list. No list for today has been received.</p>
      )}
      {results.length > 0 && (
        <p className="or-panel-note">
          In the day&apos;s top 10, over {results.length} {results.length === 1 ? "session" : "sessions"}:
          these lists {total("news")}, the same ranking without news {total("official")}.
        </p>
      )}
      {list && (
        <table aria-label="OMEGA recommendations list">
          <thead>
            <tr>
              <th>Share</th>
              <th>Price now</th>
              <th>Why</th>
              <th>Place in OMEGA&apos;s ranking</th>
              {top.length > 0 && <th>In the actual top 10</th>}
            </tr>
          </thead>
          <tbody>
            {list.picks.map((p) => (
              <tr key={p.symbol}>
                <td>
                  <Link to="/v2/stocks/$symbol" params={{ symbol: p.symbol }}>
                    {p.symbol}
                  </Link>
                </td>
                <td>
                  <LivePrice instrumentId={ids.get(p.symbol)} />
                </td>
                <td>
                  {p.headline ?? "No notable news; from the ranking alone"}
                  {p.headline && (
                    <>
                      <br />
                      <small className="dd-muted">
                        {p.source?.replaceAll("_", " ")} · {p.reason}
                      </small>
                    </>
                  )}
                </td>
                <td>{p.rank}</td>
                {top.length > 0 && <td>{top.includes(p.symbol) ? "yes" : "no"}</td>}
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  );
}
