import { Link } from "@tanstack/react-router";
import type { z } from "zod";
import { useInstrumentIds, useMe } from "@/api/queries";
import { useNow } from "@/features/paper/account";
import { LivePrice } from "@/features/realtime/TodayChange";
import { useInstrumentInterest } from "@/features/realtime/realtime-context";
import { istDate, istHm } from "@/lib/time";
import { type TrackBView, useTrackB } from "./administration-api";

type View = z.infer<typeof TrackBView>;
type Pick = NonNullable<View["newsPicks"]>[number]["picks"][number] &
  Partial<NonNullable<View["liveList"]>["picks"][number]>;

/** When a share joined the list, and how far it had already moved that day. */
function added(p: Pick) {
  if (!p.addedAt || p.morning) return "This morning";
  const at = `${istHm(new Date(p.addedAt))} IST`;
  if (p.movedBefore === null || p.movedBefore === undefined) return `${at} · earlier move not known`;
  const pct = `${Math.abs(p.movedBefore * 100).toFixed(1)}%`;
  return `${at} · already ${p.movedBefore < 0 ? "down" : "up"} ${pct}`;
}

/** Omega's one list on the Radar: its ranking among shares with notable news. Research; it places no order. */
export function OmegaNewsPicksPanel() {
  const owner = useMe().data?.role === "OWNER";
  return owner ? <Loaded /> : null;
}

function Loaded() {
  const q = useTrackB();
  return q.data ? <Picks view={q.data} /> : null;
}

function Picks({ view }: { view: View }) {
  const now = useNow(60_000);
  const morning = view.newsPicks?.[0];
  const live = view.liveList && (!morning || view.liveList.session >= morning.session) ? view.liveList : null;
  const list = live ?? morning;
  const picks: Pick[] = live?.picks ?? morning?.picks ?? [];
  // The morning list never changes, so it is shown beside the live one of the same session.
  const kept = morning?.session === live?.session ? morning : undefined;
  const ids = useInstrumentIds([...new Set([...picks, ...(kept?.picks ?? [])].map((p) => p.symbol))]);
  useInstrumentInterest([...ids.values()]);
  const isToday = list?.session === istDate(now);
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
      {live && (
        <p className="or-panel-note">
          Last changed at {istHm(new Date(live.madeAt))} IST. OMEGA changes it when news comes in, until
          15:30. A share added during the day may already have risen on its news.
        </p>
      )}
      {live && live.dropped.length > 0 && (
        <p className="or-panel-note">
          Left the list: {live.dropped.map((d) => `${d.symbol} (${d.reason})`).join("; ")}.
        </p>
      )}
      {!live && morning && (
        <p className="or-panel-note">
          Made by OMEGA at {istHm(new Date(morning.madeAt))} IST. It changes when news comes in, until 15:30.
          {!morning.provenInTime &&
            ` AuraTrade received it at ${istHm(new Date(morning.receivedAt))} IST, after 09:00, so only OMEGA's own record shows it was in time.`}
        </p>
      )}
      {list && !isToday && (
        <p className="or-panel-note">This is an earlier list. No list for today has been received.</p>
      )}
      {list && (
        <PickTable
          label="OMEGA recommendations list"
          picks={picks}
          ids={ids}
          head="Added"
          cell={(p) => added(p)}
        />
      )}
      {live && kept && (
        <>
          <h3 className="or-kept">Morning list, as made at {istHm(new Date(kept.madeAt))} IST</h3>
          <p className="or-panel-note">
            This stays as it was before the market opened, so you can see what OMEGA said first.
            {!kept.provenInTime &&
              ` AuraTrade received it at ${istHm(new Date(kept.receivedAt))} IST, after 09:00, so only OMEGA's own record shows it was in time.`}
          </p>
          <PickTable
            label="OMEGA morning list"
            picks={kept.picks}
            ids={ids}
            head="Now"
            cell={(p) => {
              if (picks.some((x) => x.symbol === p.symbol)) return "Still recommended";
              const why = live.left.find((d) => d.symbol === p.symbol)?.reason;
              return why ? `Removed: ${why}` : "Removed during the day";
            }}
          />
        </>
      )}
    </section>
  );
}

function PickTable({
  label,
  picks,
  ids,
  head,
  cell,
}: {
  label: string;
  picks: Pick[];
  ids: ReturnType<typeof useInstrumentIds>;
  head: string;
  cell: (p: Pick) => string;
}) {
  return (
    <table aria-label={label}>
      <thead>
        <tr>
          <th>Share</th>
          <th>Price now</th>
          <th>Why</th>
          <th>{head}</th>
          <th>Place in OMEGA&apos;s ranking</th>
        </tr>
      </thead>
      <tbody>
        {picks.map((p) => (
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
            <td>{cell(p)}</td>
            <td>{p.rank}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}
