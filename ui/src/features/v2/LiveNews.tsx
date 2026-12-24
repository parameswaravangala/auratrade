import { Link } from "@tanstack/react-router";
import { Newspaper, X } from "lucide-react";
import { useEffect, useState } from "react";
import { toast } from "sonner";
import { z } from "zod";
import { useInstrumentIds, useMe } from "@/api/queries";
import { useNow } from "@/features/paper/account";
import { LivePrice } from "@/features/realtime/TodayChange";
import { useInstrumentInterest, useRealtimePrice } from "@/features/realtime/realtime-context";
import { todayPct } from "@/features/realtime/realtime-prices";
import { istDayMonth, istHm } from "@/lib/time";
import { type LiveStory, sendNewsShown, useLiveNews } from "./administration-api";
import { seenNews, useSeenNews, warnedNews } from "./news-memory";
import "./live-news.css";

const FILTERS = ["All", "News on my shares", "News on OMEGA's picks", "India", "World"] as const;
type Filter = (typeof FILTERS)[number];
/** The instruments endpoint answers for at most 50 shares; the newest stories matter most. */
const MAX_LIVE = 50;
const MAX_SHARES = 4;
/** Older news is in the panel, but no longer worth interrupting someone for. */
const WARN_FOR_MS = 2 * 3_600_000;

const held = (s: LiveStory) => s.shares.some((x) => x.held);
const listed = (s: LiveStory) => s.shares.some((x) => x.listed);
const SHOWS: Record<Filter, (s: LiveStory) => boolean> = {
  All: () => true,
  "News on my shares": held,
  "News on OMEGA's picks": listed,
  India: (s) => !s.world,
  World: (s) => s.world,
};
const EMPTY: Record<Filter, string> = {
  All: "No news in the last 24 hours.",
  "News on my shares": "No news in the last 24 hours on the shares you hold.",
  "News on OMEGA's picks": "No news in the last 24 hours on OMEGA's picks.",
  India: "No news from India in the last 24 hours.",
  World: "No world news in the last 24 hours.",
};
type Share = LiveStory["shares"][number];
const EFFECT = { good: "▲ Positive", bad: "▼ Negative", unclear: "Unclear" } as const;
const ADVICE: Record<Share["action"], string> = {
  BUY: "Consider buying",
  WATCH: "Watch",
  AVOID: "Don't buy now",
  ADD: "Consider adding",
  HOLD: "Hold",
  REDUCE: "Consider selling half",
  EXIT: "Consider selling all",
  REVIEW: "Read and decide",
};
/** A share already up this much today is not bought after the news; the same limit as for adding to a holding. */
const RISEN_PCT = 5;

/** One share of a story: its price, what the news may mean for it, and what the fixed rules suggest. */
function ShareRow({ share: x, id }: { share: Share; id: number | undefined }) {
  const price = useRealtimePrice(id);
  const pct = todayPct(price);
  let label = ADVICE[x.action];
  let why = x.advice;
  if (x.action === "BUY" && (pct === null || price?.status !== "RECENT_UNVERIFIED")) {
    label = "Wait";
    why += " There is no live price to check it against.";
  } else if (x.action === "BUY" && pct !== null && pct >= RISEN_PCT) {
    label = "Wait";
    why += ` It is already up ${pct.toFixed(1)}% today.`;
  }
  return (
    <div className="ln-share">
      <div>
        <Link to="/v2/stocks/$symbol" params={{ symbol: x.symbol }}>
          {x.symbol}
        </Link>{" "}
        <LivePrice instrumentId={id} />
        {x.held && <b className="ln-mark">You hold it</b>}
        {x.listed && <b className="ln-mark">OMEGA pick</b>}
      </div>
      <div>
        <b className={`ln-${x.effect}`}>
          {EFFECT[x.effect]}
          {x.grave && " · serious"}
        </b>
        {" → "}
        <b>{label}</b>
        <small>{why}</small>
      </div>
    </div>
  );
}

function ago(at: Date, now: Date) {
  const minutes = Math.max(0, Math.floor((now.getTime() - at.getTime()) / 60_000));
  if (minutes < 1) return "Just now";
  if (minutes < 60) return `${String(minutes)} min ago`;
  const hours = Math.floor(minutes / 60);
  return hours === 1 ? "1 hour ago" : `${String(hours)} hours ago`;
}

/** When it was published, reached AuraTrade and first appeared on a screen; the date is shown when it is not today's. */
function times(s: LiveStory, now: Date) {
  const clock = (d: Date) => (istDayMonth(d) === istDayMonth(now) ? "" : `${istDayMonth(d)} `) + istHm(d);
  const part = (name: string, iso: string | null) => (iso ? ` · ${name} ${clock(new Date(iso))}` : "");
  return `Published ${clock(new Date(s.at))}${part("Received", s.receivedAt)}${part("Displayed", s.shownAt)} IST`;
}

/** The feed itself, on the Radar and in the side view. Reading matter; it proposes nothing. */
function Feed() {
  const q = useLiveNews(true);
  const now = useNow(30_000);
  const [filter, setFilter] = useState<Filter>("All");
  const [before] = useState(() => new Set(seenNews.read())); // stays, so "New" does not vanish while reading
  const all = q.data?.stories;
  useEffect(() => {
    if (all) seenNews.add(all.map((s) => s.id));
  }, [all]);
  const stories = (all ?? []).filter(SHOWS[filter]);
  const unshown = JSON.stringify(stories.filter((s) => s.shownAt === null).map((s) => s.id));
  useEffect(() => {
    const report = () => {
      const ids = z.array(z.string()).parse(JSON.parse(unshown));
      // A page in the background shows nothing. A failure is tried again with the next news.
      if (ids.length > 0 && document.visibilityState === "visible") sendNewsShown(ids).catch(() => undefined);
    };
    report();
    document.addEventListener("visibilitychange", report);
    return () => {
      document.removeEventListener("visibilitychange", report);
    };
  }, [unshown, q.dataUpdatedAt]);
  const symbols = [
    ...new Set(stories.flatMap((s) => s.shares.slice(0, MAX_SHARES).map((x) => x.symbol))),
  ].slice(0, MAX_LIVE);
  const ids = useInstrumentIds(symbols);
  useInstrumentInterest([...ids.values()]);

  if (q.isPending) return <p className="ln-note">Loading the news.</p>;
  if (q.isError) return <p className="ln-note">The news could not be loaded.</p>;
  return (
    <>
      <div className="ln-filters" role="group" aria-label="Which news">
        {FILTERS.map((f) => (
          <button
            key={f}
            type="button"
            aria-pressed={f === filter}
            onClick={() => {
              setFilter(f);
            }}
          >
            {f}
          </button>
        ))}
        <span className="ln-note">
          {q.data.receivedAt ? `Last news received ${istHm(new Date(q.data.receivedAt))} IST` : ""}
        </span>
      </div>
      {stories.length === 0 && (
        <p className="ln-note">
          {q.data.receivedAt === null ? "No news has been received from OMEGA yet." : EMPTY[filter]}
        </p>
      )}
      <ol className="ln-list">
        {stories.map((s) => {
          const at = new Date(s.at);
          return (
            <li key={s.id} className={held(s) ? "ln-held" : undefined}>
              <time dateTime={s.at} title={`${istDayMonth(at)} ${istHm(at)} IST`}>
                {ago(at, now)}
                {!before.has(s.id) && <b className="ln-new">New</b>}
              </time>
              <div className={s.shares.length === 0 ? "ln-wide" : undefined}>
                {s.link ? (
                  <a href={s.link} target="_blank" rel="noopener noreferrer">
                    {s.headline}
                  </a>
                ) : (
                  <span>{s.headline}</span>
                )}
                <small title={s.sources.replaceAll("_", " ")}>
                  {s.publishers > 1 ? `${String(s.publishers)} publishers` : s.sources.replaceAll("_", " ")}
                </small>
                <small>{times(s, now)}</small>
              </div>
              {s.shares.length > 0 && (
                <div className="ln-shares">
                  {s.shares.slice(0, MAX_SHARES).map((x) => (
                    <ShareRow key={x.symbol} share={x} id={ids.get(x.symbol)} />
                  ))}
                  {s.shares.length > MAX_SHARES && <small>and {s.shares.length - MAX_SHARES} more</small>}
                </div>
              )}
            </li>
          );
        })}
      </ol>
      <p className="ln-note">
        Positive or negative is read from the words of a headline and can be wrong. The suggestions follow
        fixed rules, are not proven, and place no order. Open the story to check. check.
      </p>
    </>
  );
}

export function LiveNewsPanel() {
  const owner = useMe().data?.role === "OWNER";
  if (!owner) return null;
  return (
    <section className="or-panel or-compare ln-panel" aria-label="Live news">
      <header>
        <b>Live news</b>
        <span className="or-panel-note">Newest first · not a recommendation</span>
      </header>
      <Feed />
    </section>
  );
}

/** Serious news about a share someone holds or OMEGA lists, or any bad news about a held share. */
const matters = (s: LiveStory) =>
  s.shares.some((x) => (x.grave && (x.held || x.listed)) || (x.effect === "bad" && x.held));

/** The button on every screen: how much is unread, the feed in a side view, and the warnings. */
export function LiveNewsButton({ className }: { className?: string }) {
  const owner = useMe().data?.role === "OWNER";
  const stories = useLiveNews(owner).data?.stories;
  const seen = useSeenNews();
  const [open, setOpen] = useState(false);
  useEffect(() => {
    for (const s of stories ?? []) {
      if (!matters(s) || warnedNews.read().has(s.id)) continue;
      warnedNews.add([s.id]);
      if (Date.now() - new Date(s.at).getTime() > WARN_FOR_MS) continue;
      const who = s.shares.filter((x) => x.held || x.listed);
      toast.warning(`${who.map((x) => x.symbol).join(", ")}: ${s.headline}`, {
        description: who.some((x) => x.held)
          ? "You hold it. Read the story, then see Your holdings on the Radar."
          : "It is on OMEGA's list. Read the story before acting on it.",
        duration: 30_000,
        closeButton: true,
      });
    }
  }, [stories]);
  useEffect(() => {
    if (!open) return;
    const escape = (e: KeyboardEvent) => {
      if (e.key === "Escape") setOpen(false);
    };
    window.addEventListener("keydown", escape);
    return () => {
      window.removeEventListener("keydown", escape);
    };
  }, [open]);
  if (!owner) return null;
  const unread = stories?.filter((s) => !seen.has(s.id)).length ?? 0;
  return (
    <div className="ln-button">
      <button
        type="button"
        className={className}
        aria-label={unread > 0 ? `Live news, ${String(unread)} unread` : "Live news"}
        aria-expanded={open}
        onClick={() => {
          setOpen(!open);
        }}
      >
        <Newspaper size={18} />
        {unread > 0 && <span className="notif-count">{unread > 99 ? "99+" : unread}</span>}
      </button>
      {open && (
        <section className="ln-side" aria-label="Live news side view">
          <header>
            <b>Live news</b>
            <button
              type="button"
              aria-label="Close live news"
              onClick={() => {
                setOpen(false);
              }}
            >
              <X size={16} />
            </button>
          </header>
          <Feed />
        </section>
      )}
    </div>
  );
}
