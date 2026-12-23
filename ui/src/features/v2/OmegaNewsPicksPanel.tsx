import { Link } from "@tanstack/react-router";
import type { z } from "zod";
import { useInstrumentIds, useMe } from "@/api/queries";
import { useNow } from "@/features/paper/account";
import { LivePrice } from "@/features/realtime/TodayChange";
import { useInstrumentInterest } from "@/features/realtime/realtime-context";
import { istDate, istHm } from "@/lib/time";
import { type TrackBView, useTrackB } from "./administration-api";

type View = z.infer<typeof TrackBView>;

/** Omega's experimental second list, made with news, beside the official one. It places no order. */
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
  const results = compared(view);
  const total = (key: "news" | "official") => results.reduce((sum, r) => sum + r[key], 0);
  return (
    <section className="or-panel or-compare" aria-label="OMEGA picks with news">
      <header>
        <b>OMEGA picks with news {list ? (isToday ? "today" : `for ${list.session}`) : ""}</b>
        <span className="or-panel-note">Experiment · not validated · no orders</span>
      </header>
      <p className="or-panel-note">
        Shares with notable news come first, in the order of OMEGA&apos;s own ranking. The official list above does
        not use news.
      </p>
      {!list && <p className="or-panel-note">No list made with news has been received from OMEGA yet.</p>}
      {list && (
        <p className="or-panel-note">
          Fixed by OMEGA at {istHm(new Date(list.madeAt))} IST.
          {!list.provenInTime &&
            ` AuraTrade received it at ${istHm(new Date(list.receivedAt))} IST, after 09:00, so only OMEGA's own record shows it was in time.`}
        </p>
      )}
      {results.length > 0 && (
        <p className="or-panel-note">
          In the day&apos;s top 10, over {results.length} {results.length === 1 ? "session" : "sessions"}: with news{" "}
          {total("news")}, official {total("official")}.
        </p>
      )}
      {list && (
        <table aria-label="Picks with news">
          <thead>
            <tr>
              <th>Share</th>
              <th>Price now</th>
              <th>Why</th>
              <th>Place in OMEGA&apos;s ranking</th>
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
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  );
}
