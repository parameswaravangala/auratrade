import { useFeedMonitorStatus } from "@/api/queries";
import { Panel } from "@/components/Panel";
import { ErrorState, Loading } from "@/components/States";

const stateTone: Record<string, string> = {
  STREAMING: "tag tag-a",
  CONNECTED_IDLE: "tag tag-w",
  CONNECTED_UNSUBSCRIBED: "tag tag-r",
  CONNECTED_STALE: "tag tag-w",
  CONNECTING: "tag tag-w",
  RECONNECTING: "tag tag-w",
  DISABLED: "tag",
  MISCONFIGURED: "tag tag-r",
  ERROR: "tag tag-r",
  DISCONNECTED: "tag tag-r",
};

function time(value: string | null): string {
  return value
    ? new Date(value).toLocaleTimeString("en-IN", {
        hour12: false,
        timeZone: "Asia/Kolkata",
      })
    : "—";
}

function age(value: string | null): string {
  if (!value) return "No observation";
  const seconds = Math.max(0, Math.floor((Date.now() - new Date(value).getTime()) / 1000));
  if (seconds < 60) return `${seconds}s ago`;
  return `${Math.floor(seconds / 60)}m ${seconds % 60}s ago`;
}

export function LiveFeedMonitor() {
  const query = useFeedMonitorStatus();
  const queue = query.data
    ? [
        query.data.persistence.queueDepth.toLocaleString("en-IN"),
        query.data.persistence.queueCapacity.toLocaleString("en-IN"),
      ].join(" / ")
    : "—";
  return (
    <Panel
      title="Live feed monitor"
      aside="Upstox WebSocket · refreshes every 3s"
      className="xl:col-span-3"
      delay={25}
    >
      {query.isPending ? (
        <Loading />
      ) : query.isError ? (
        <ErrorState
          error={query.error}
          onRetry={() => {
            void query.refetch();
          }}
        />
      ) : (
        <div className="grid gap-4 lg:grid-cols-[1.2fr_1fr]">
          <section className="rounded-xl border border-[var(--line)] p-4">
            <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
              <div className="text-sm font-semibold">WebSocket connection</div>
              <span className={stateTone[query.data.feed.state] ?? "tag"}>
                {query.data.feed.state.replaceAll("_", " ")}
              </span>
            </div>
            <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
              <Metric label="Subscriptions" value={String(query.data.feed.activeSubscriptions)} />
              <Metric
                label="NIFTY 500 mapped"
                value={
                  query.data.nifty500.mappedSubscriptions.toLocaleString("en-IN") +
                  " / " +
                  query.data.nifty500.constituents.toLocaleString("en-IN")
                }
              />
              <Metric
                label="Universe status"
                value={query.data.nifty500.state.replaceAll("_", " ")}
              />
              <Metric
                label="Ticks received"
                value={query.data.feed.receivedTicks.toLocaleString("en-IN")}
              />
              <Metric
                label="Avg ticks / sec"
                value={query.data.feed.averageTicksPerSecond.toFixed(1)}
              />
              <Metric label="Last tick" value={age(query.data.feed.lastTickAt)} />
              <Metric
                label="Ticks last min"
                value={query.data.feed.ticksLastMinute.toLocaleString("en-IN")}
              />
              <Metric label="Last frame" value={age(query.data.feed.lastFrameAt)} />
            </div>
            <div className="mt-3 flex flex-wrap gap-x-5 gap-y-1 text-xs text-[var(--muted)]">
              <span>Connected: {time(query.data.feed.lastConnectedAt)}</span>
              <span>Last disconnect: {time(query.data.feed.lastDisconnectedAt)}</span>
              <span>Last reconnect: {time(query.data.feed.lastReconnectAt)}</span>
            </div>
            {query.data.nifty500.detail && query.data.nifty500.state !== "READY" && (
              <p className="mt-3 break-words text-xs text-[var(--muted)]">
                NIFTY 500: {query.data.nifty500.detail}
              </p>
            )}
            {query.data.feed.state === "MISCONFIGURED" && (
              <div
                className="mt-3 rounded-lg border border-[var(--danger)]/40 bg-[var(--danger)]/5 p-3"
              >
                <div className="text-sm font-semibold text-[var(--danger)]">
                  Missing Upstox access token
                </div>
                <p className="mt-1 text-xs text-[var(--muted)]">
                  The backend process has no UPSTOX_ACCESS_TOKEN value. Add a valid Upstox
                  access token to the backend environment or run configuration, then restart
                  the Spring Boot application. The token is intentionally never shown here.
                </p>
              </div>
            )}
            {query.data.feed.lastError && (
              <p className="mt-3 break-words text-xs text-[var(--danger)]">
                Latest feed error: {query.data.feed.lastError}
              </p>
            )}
          </section>
          <section className="rounded-xl border border-[var(--line)] p-4">
            <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
              <div className="text-sm font-semibold">Candle persistence</div>
              <span className={query.data.persistence.blocked ? "tag tag-r" : "tag tag-a"}>
                {query.data.persistence.blocked
                  ? "BLOCKED"
                  : query.data.persistence.running
                    ? "RUNNING"
                    : "STOPPED"}
              </span>
            </div>
            <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
              <Metric label="Queue" value={queue} />
              <Metric label="In flight" value={String(query.data.persistence.inFlight)} />
              <Metric
                label="Persisted"
                value={query.data.persistence.persistedCount.toLocaleString("en-IN")}
              />
              <Metric label="Last success" value={age(query.data.persistence.lastPersistedAt)} />
            </div>
            <div className="mt-3 flex flex-wrap gap-x-5 gap-y-1 text-xs text-[var(--muted)]">
              <span>Failures: {query.data.persistence.failureCount}</span>
              <span>Overflows: {query.data.persistence.overflowCount}</span>
            </div>
            {query.data.persistence.lastError && (
              <p className="mt-3 break-words text-xs text-[var(--danger)]">
                Latest persistence error: {query.data.persistence.lastError}
              </p>
            )}
          </section>
          <p className="text-xs text-[var(--muted)] lg:col-span-2">
            Socket connectivity, tick reception and candle persistence are
            independent health signals. Counters and queue depth are process-local;
            they reset on application restart. Snapshot observed at{" "}
            {time(query.data.observedAt)}.
          </p>
        </div>
      )}
    </Panel>
  );
}

function Metric({ label, value }: { label: string; value: string }) {
  return (
    <div>
      <div className="text-[11px] uppercase tracking-wide text-[var(--muted)]">{label}</div>
      <div className="mt-1 text-sm font-semibold tabular-nums">{value}</div>
    </div>
  );
}
