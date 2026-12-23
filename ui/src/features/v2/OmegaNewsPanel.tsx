import { Link } from "@tanstack/react-router";
import type { z } from "zod";
import { useInstrumentIds, useMe } from "@/api/queries";
import { LivePrice } from "@/features/realtime/TodayChange";
import { useInstrumentInterest } from "@/features/realtime/realtime-context";
import { istDate, istHm } from "@/lib/time";
import { useNow } from "@/features/paper/account";
import { type NewsWatch, useTrackB } from "./administration-api";

type News = z.infer<typeof NewsWatch>;

/** The instruments endpoint answers for at most 50 shares; the first stories matter most. */
const MAX_LIVE = 50;
const when = (iso: string) => `${istDate(new Date(iso))} ${istHm(new Date(iso))}`;

/** Omega's news to watch: a reading list with links and live prices. It ranks no share and proposes nothing. */
export function OmegaNewsPanel() {
  const owner = useMe().data?.role === "OWNER";
  return owner ? <Loaded /> : null;
}

function Loaded() {
  const q = useTrackB();
  return q.data ? <Stories news={q.data.news ?? null} /> : null;
}

function Stories({ news }: { news: News | null }) {
  const now = useNow(60_000);
  const symbols = [...new Set(news?.items.flatMap((i) => i.shares.map((s) => s.symbol)) ?? [])];
  const ids = useInstrumentIds(symbols.slice(0, MAX_LIVE));
  useInstrumentInterest([...ids.values()]);
  const isToday = news?.session === istDate(now);
  return (
    <section className="or-panel or-compare" aria-label="News to watch">
      <header>
        <b>News to watch {news ? (isToday ? "today" : `for ${news.session}`) : ""}</b>
        <span className="or-panel-note">Reading list · not a recommendation · not validated</span>
      </header>
      {!news && <p className="or-panel-note">No news list has been received from Omega yet.</p>}
      {news && (
        <p className="or-panel-note">
          Updated {when(news.madeAt)} IST from {news.stories} stories.{" "}
          {news.frozenAt
            ? `The list Omega fixed at ${istHm(new Date(news.frozenAt))} IST is the one checked after the close.`
            : "No list was fixed before 09:00, so this session is not checked."}
        </p>
      )}
      {news && !isToday && <p className="or-panel-note">This is an earlier list.</p>}
      {news?.items.length === 0 && <p className="or-panel-note">No story was linked to a NIFTY 500 share.</p>}
      {news && news.items.length > 0 && (
        <table aria-label="News stories">
          <thead>
            <tr>
              <th>Story</th>
              <th>Shares it may matter to</th>
            </tr>
          </thead>
          <tbody>
            {news.items.map((item) => (
              <tr key={`${item.at} ${item.headline}`}>
                <td>
                  {item.link ? (
                    <a href={item.link} target="_blank" rel="noopener noreferrer">
                      {item.headline}
                    </a>
                  ) : (
                    item.headline
                  )}
                  <br />
                  <small className="dd-muted">
                    {when(item.at)} IST · {item.sources.replaceAll("_", " ")}
                  </small>
                </td>
                <td>
                  {item.shares.map((s) => (
                    <div key={s.symbol}>
                      <Link to="/v2/stocks/$symbol" params={{ symbol: s.symbol }}>
                        {s.symbol}
                      </Link>{" "}
                      <LivePrice instrumentId={ids.get(s.symbol)} />{" "}
                      <small className="dd-muted">{s.reason}</small>
                    </div>
                  ))}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  );
}
