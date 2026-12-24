import { useSyncExternalStore } from "react";

/** Which stories this browser has shown or warned about. Ids only; the oldest are forgotten. */
const LIMIT = 600;
function memory(key: string) {
  let ids: ReadonlySet<string> | undefined;
  const listeners = new Set<() => void>();
  const read = () => {
    if (!ids) {
      try {
        const kept: unknown = JSON.parse(localStorage.getItem(key) ?? "[]");
        ids = new Set(Array.isArray(kept) ? kept.filter((k) => typeof k === "string") : []);
      } catch {
        ids = new Set();
      }
    }
    return ids;
  };
  return {
    read,
    add: (more: string[]) => {
      const now = read();
      const fresh = more.filter((id) => !now.has(id));
      if (fresh.length === 0) return;
      ids = new Set([...now, ...fresh].slice(-LIMIT));
      try {
        localStorage.setItem(key, JSON.stringify([...ids]));
      } catch {
        // Without storage it is remembered until the page closes.
      }
      listeners.forEach((l) => {
        l();
      });
    },
    forget: () => {
      ids = undefined;
    },
    subscribe: (l: () => void) => {
      listeners.add(l);
      return () => listeners.delete(l);
    },
  };
}
export const seenNews = memory("auratrade.news.seen");
export const warnedNews = memory("auratrade.news.warned");
export const useSeenNews = () => useSyncExternalStore(seenNews.subscribe, seenNews.read);
