import { z } from "zod";
import { getJson, onAuthEvent } from "@/api/client";
import { PaperLiveValuation } from "@/api/schemas";

const identity = z.number().int().positive().max(Number.MAX_SAFE_INTEGER);
const timestamp = z.iso.datetime({ offset: true }).nullable();
const snapshotPrice = z.object({
  instrumentId: identity,
  price: z.number().positive().nullable(),
  marketTime: timestamp,
  receivedAt: timestamp,
  barStart: timestamp,
  source: z.string().nullable(),
  status: z.enum(["RECENT_UNVERIFIED", "LAST_AVAILABLE", "DAILY_CLOSE", "UNAVAILABLE"]),
  previousClose: z.number().positive().nullish(),
});
const tick = z.object({
  instrumentId: identity,
  lastPrice: z.number().positive(),
  marketTime: z.iso.datetime({ offset: true }),
  receivedAt: z.iso.datetime({ offset: true }),
  status: z.enum(["RECENT_UNVERIFIED", "LAST_AVAILABLE"]),
  previousClose: z.number().positive().nullish(),
});
const ready = z.object({ connectionId: z.uuid() });

export type DisplayPrice = z.infer<typeof snapshotPrice>;

/** Percent change from the previous session's close; null without both prices, or for an old close. */
export function todayPct(p: DisplayPrice | undefined): number | null {
  if (!p?.price || !p.previousClose || p.status === "DAILY_CLOSE") return null;
  return (p.price / p.previousClose - 1) * 100;
}

export function mergePrice(old: DisplayPrice | undefined, next: DisplayPrice): DisplayPrice {
  if (!old || old.price === null) return next;
  if (next.price === null) return { ...old, status: "LAST_AVAILABLE" };
  const oldTime = Date.parse(old.marketTime ?? old.barStart ?? "");
  const nextTime = Date.parse(next.marketTime ?? next.barStart ?? "");
  if (Number.isFinite(oldTime) && (!Number.isFinite(nextTime) || nextTime < oldTime)) return old;
  if (nextTime === oldTime && old.receivedAt && next.receivedAt) {
    if (Date.parse(next.receivedAt) < Date.parse(old.receivedAt)) return old;
  }
  return next;
}

/** One instance per authenticated UI root. No execution or recommendation decisions. */
export class RealtimePrices {
  constructor(private readonly recommendationsChanged: () => void = () => {}) {}

  private stream: EventSource | undefined;
  private connection: string | undefined;
  private generation = 0;
  private revision = 0;
  private pending = false;
  private running = false;
  private abort: AbortController | undefined;
  private retry: ReturnType<typeof setTimeout> | undefined;
  private authCleanup: (() => void) | undefined;
  private readonly accountInterests = new Map<symbol, number>();
  private readonly valuations = new Map<number, PaperLiveValuation>();
  private readonly interests = new Map<symbol, ReadonlySet<number>>();
  private readonly prices = new Map<number, DisplayPrice>();
  private readonly listeners = new Set<() => void>();

  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };

  get = (id: number) => this.prices.get(id);

  getValuation = (id: number) => this.valuations.get(id);

  registerAccount(id: number): () => void {
    if (!Number.isSafeInteger(id) || id <= 0) return () => {};
    const key = Symbol();
    this.accountInterests.set(key, id);
    if (this.accountUnion().size > 4) {
      this.accountInterests.delete(key);
      return () => {};
    }
    this.refresh();
    return () => {
      this.accountInterests.delete(key);
      if (!this.accountUnion().has(id)) this.valuations.delete(id);
      this.refresh();
    };
  }

  private accountUnion(): Set<number> {
    return new Set(this.accountInterests.values());
  }

  register(ids: readonly number[]): () => void {
    const valid = new Set(ids.filter((id) => Number.isSafeInteger(id) && id > 0));
    const key = Symbol();
    this.interests.set(key, valid);
    if (this.union().size > 500) {
      this.interests.delete(key);
      throw new Error("Realtime instrument limit exceeded");
    }
    this.refresh();
    return () => {
      this.interests.delete(key);
      this.refresh();
    };
  }

  start(): void {
    if (this.stream) return;
    this.authCleanup = onAuthEvent(() => {
      this.stop();
    });
    const stream = new EventSource("/api/v1/events/stream");
    this.stream = stream;
    stream.addEventListener("connection.ready", (event: MessageEvent<string>) => {
      if (this.stream !== stream) return;
      const parsed = ready.safeParse(this.decode(event.data));
      if (!parsed.success) return;
      this.invalidate();
      this.connection = parsed.data.connectionId;
      this.recommendationsChanged();
      this.refresh();
    });
    stream.addEventListener("portfolio.valuation.updated", (event: MessageEvent<string>) => {
      if (this.stream !== stream || !this.connection) return;
      const parsed = PaperLiveValuation.safeParse(this.decode(event.data));
      if (!parsed.success || !this.accountUnion().has(parsed.data.accountId)) return;
      const next = parsed.data;
      const old = this.valuations.get(next.accountId);
      if (old && Date.parse(next.asOf) <= Date.parse(old.asOf)) return;
      this.valuations.set(next.accountId, next);
      this.notify();
    });
    stream.addEventListener("recommendations.changed", () => {
      // The server includes recent revision payloads. Reconcile against the durable API.
      if (this.stream === stream && this.connection) this.recommendationsChanged();
    });
    stream.addEventListener("snapshot.required", () => {
      if (this.stream === stream) this.refresh();
    });
    stream.addEventListener("market.quotes.updated", (event: MessageEvent<string>) => {
      if (this.stream !== stream || !this.connection) return;
      const parsed = z.array(tick).max(500).safeParse(this.decode(event.data));
      if (!parsed.success) {
        this.refresh();
        return;
      }
      this.apply(
        parsed.data.map((p) => ({
          instrumentId: p.instrumentId,
          price: p.lastPrice,
          marketTime: p.marketTime,
          receivedAt: p.receivedAt,
          barStart: null,
          source: null,
          status: p.status,
          previousClose: p.previousClose,
        })),
      );
    });
    stream.onerror = () => {
      if (this.stream === stream) this.invalidate();
    };
  }

  stop(): void {
    this.stream?.close();
    this.stream = undefined;
    this.authCleanup?.();
    this.authCleanup = undefined;
    this.invalidate();
    this.prices.clear();
    this.notify();
  }

  private union(): Set<number> {
    return new Set([...this.interests.values()].flatMap((ids) => [...ids]));
  }

  private decode(data: string): unknown {
    try {
      return JSON.parse(data);
    } catch {
      return null;
    }
  }

  private notify(): void {
    for (const listener of this.listeners) listener();
  }

  private invalidate(): void {
    this.generation++;
    this.connection = undefined;
    this.valuations.clear();
    this.abort?.abort();
    if (this.retry !== undefined) clearTimeout(this.retry);
    this.retry = undefined;
    for (const [id, price] of this.prices) {
      if (price.status === "RECENT_UNVERIFIED") {
        this.prices.set(id, { ...price, status: "LAST_AVAILABLE" });
      }
    }
    this.notify();
  }

  private apply(rows: DisplayPrice[]): void {
    const ids = this.union();
    for (const row of rows) {
      if (ids.has(row.instrumentId)) {
        this.prices.set(row.instrumentId, mergePrice(this.prices.get(row.instrumentId), row));
      }
    }
    this.notify();
  }

  private refresh(): void {
    this.revision++;
    const ids = this.union();
    for (const id of this.prices.keys()) {
      if (!ids.has(id)) this.prices.delete(id);
    }
    this.notify();
    this.pending = true;
    if (!this.running && this.connection) void this.reconcile();
  }

  private resumePending(): void {
    if (this.pending && this.connection && this.retry === undefined) void this.reconcile();
  }

  private async reconcile(): Promise<void> {
    const connection = this.connection;
    if (!connection || this.running) return;
    this.running = true;
    this.pending = false;
    const generation = this.generation;
    const revision = this.revision;
    const abort = new AbortController();
    this.abort = abort;
    const path = "/api/v1/events/subscriptions/" + connection;
    try {
      await getJson(path, z.null(), {
        method: "PUT",
        contentType: "application/json",
        body: JSON.stringify({ instrumentIds: [...this.union()] }),
        signal: abort.signal,
      });
      // Account interests are replaced on the same serialized reconciliation loop.
      await getJson(path + "/accounts", z.null(), {
        method: "PUT",
        contentType: "application/json",
        body: JSON.stringify({ accountIds: [...this.accountUnion()] }),
        signal: abort.signal,
      }).catch(() => {
        // An unavailable or denied subscription must not break public quote recovery.
        this.valuations.clear();
        this.notify();
      });
      const rows = await getJson(path + "/quotes", z.array(snapshotPrice).max(500), {
        signal: abort.signal,
      });
      if (generation === this.generation && revision === this.revision) this.apply(rows);
    } catch {
      if (generation === this.generation) {
        for (const [id, price] of this.prices) {
          if (price.status === "RECENT_UNVERIFIED") {
            this.prices.set(id, { ...price, status: "LAST_AVAILABLE" });
          }
        }
        this.notify();
        this.retry = setTimeout(() => {
          this.retry = undefined;
          this.refresh();
        }, 2000);
      }
    } finally {
      this.running = false;
      this.resumePending();
    }
  }
}
