import { useState } from "react";
import { Pause, Play } from "lucide-react";
import { useMe } from "@/api/queries";
import { useNow } from "@/features/paper/account";
import { istHm } from "@/lib/time";
import { useBreakingNews } from "./administration-api";
import "./breaking-strip.css";

const HOURS = 12;
const SECONDS_PER_STORY = 9;

/** Headlines several publishers carry, scrolling on every screen. It stops under the pointer, on focus or by button. */
export function BreakingStrip() {
  const owner = useMe().data?.role === "OWNER";
  const q = useBreakingNews(owner);
  const now = useNow(60_000);
  const [paused, setPaused] = useState(false);
  const items = (q.data?.items ?? []).filter(
    (i) => now.getTime() - new Date(i.at).getTime() < HOURS * 3_600_000,
  );
  if (!owner || items.length === 0) return null;
  const row = (copy: boolean) => (
    <ul aria-hidden={copy || undefined}>
      {items.map((i) => (
        <li key={`${i.at} ${i.headline}`}>
          <time dateTime={i.at}>{istHm(new Date(i.at))}</time>
          {i.link ? (
            <a href={i.link} target="_blank" rel="noopener noreferrer" tabIndex={copy ? -1 : undefined}>
              {i.headline}
            </a>
          ) : (
            <span>{i.headline}</span>
          )}
          <small title={i.sources.replaceAll("_", " ")}>
            {i.publishers} {i.publishers === 1 ? "source" : "publishers"}
          </small>
        </li>
      ))}
    </ul>
  );
  return (
    <section className={"v2-breaking" + (paused ? " v2-breaking-paused" : "")} aria-label="Breaking news">
      <b>Breaking</b>
      <div className="v2-breaking-window">
        <div
          className="v2-breaking-track"
          style={{ animationDuration: `${String(Math.max(items.length, 3) * SECONDS_PER_STORY)}s` }}
        >
          {row(false)}
          {row(true)}
        </div>
      </div>
      <button
        type="button"
        aria-label={paused ? "Resume breaking news" : "Pause breaking news"}
        onClick={() => {
          setPaused(!paused);
        }}
      >
        {paused ? <Play size={14} /> : <Pause size={14} />}
      </button>
    </section>
  );
}
