import { Link } from "@tanstack/react-router";
import { Newspaper, X } from "lucide-react";
import { useEffect, useState } from "react";
import { toast } from "sonner";
import { useInstrumentIds, useMe } from "@/api/queries";
import { useNow } from "@/features/paper/account";
import { LivePrice } from "@/features/realtime/TodayChange";
import { useInstrumentInterest } from "@/features/realtime/realtime-context";
import { istDayMonth, istHm } from "@/lib/time";
import { type LiveStory, useLiveNews } from "./administration-api";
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
const LOOKS = { good: "Looks good", bad: "Looks bad", unclear: "Unclear" } as const;

function ago(at: Date, now: Date) {
  const minutes = Math.max(0, Math.floor((now.getTime() - at.getTime()) / 60_000));
  if (minutes < 1) return "Just now";
  if (minutes < 60) return `${String(minutes)} min ago`;
  const hours = Math.floor(minutes / 60);
  return hours === 1 ? "1 hour ago" : `${String(hours)} hours ago`;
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
              </div>
              {s.shares.length > 0 && (
                <div className="ln-shares">
                  {s.shares.slice(0, MAX_SHARES).map((x) => (
                    <div key={x.symbol} title={x.reason}>
                      <Link to="/v2/stocks/$symbol" params={{ symbol: x.symbol }}>
                        {x.symbol}
                      </Link>{" "}
                      <LivePrice instrumentId={ids.get(x.symbol)} />
                      {x.held && <b className="ln-mark">You hold it</b>}
                      {x.listed && <b className="ln-mark">On OMEGA&apos;s list</b>}
                    </div>
                  ))}
                  {s.shares.length > MAX_SHARES && <small>and {s.shares.length - MAX_SHARES} more</small>}
                </div>
              )}
              <span className={`ln-looks ln-${s.effect ?? "none"}`}>
                {s.grave ? "Serious" : s.effect ? LOOKS[s.effect] : ""}
              </span>
            </li>
          );
        })}
      </ol>
      <p className="ln-note">
        What a story may mean is read from the words of its headline and can be wrong. Open the story to
        check.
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
const matters = (s: LiveStory) => (s.grave && (held(s) || listed(s))) || (s.effect === "bad" && held(s));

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
