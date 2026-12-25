import { Fragment, useState } from "react";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { z } from "zod";
import { getJson } from "@/api/client";
import { useFeedMonitorStatus, useIntelligenceFeeds, useJobsDashboard, useRunJobNow } from "@/api/queries";
import type { FeedMonitorStatus, ScheduledJobView } from "@/api/schemas";
import { AuditedSwitch } from "./AuditedSwitch";
import { JobSwitch, useJobHolds } from "./JobControls";
import { fmt, istWhen, relative, statusWords, tone } from "./jobs-format";
import { minutesSince, useLimits } from "./OperationsRecords";

const LIVE = "live-prices";
const endpoint = "/api/v1/operations/configuration";
const version = z.object({
  revision: z.number(),
  settings: z.record(z.string(), z.union([z.boolean(), z.number(), z.string()])),
});

/**
 * Changes one setting of a source on top of its newest version. The server refuses it if someone
 * else changed the source in between, and keeps who, when and why.
 */
function useSourceSetting(scope: string) {
  const client = useQueryClient();
  return useMutation({
    mutationFn: async (change: { patch: Record<string, boolean | number>; reason: string }) => {
      const [head] = await getJson(`${endpoint}?scope=${encodeURIComponent(scope)}`, z.array(version).min(1));
      if (!head) throw new Error("This source has no stored settings.");
      return getJson(endpoint, version, {
        method: "POST",
        contentType: "application/json",
        body: JSON.stringify({
          scope,
          expectedRevision: head.revision,
          reason: change.reason,
          settings: { ...head.settings, ...change.patch },
        }),
      });
    },
    onSettled: () =>
      Promise.all([
        client.invalidateQueries({ queryKey: ["operations", "intelligence-feeds"] }),
        client.invalidateQueries({ queryKey: ["marketdata", "feed-status"] }),
        client.invalidateQueries({ queryKey: ["operations", "overview"] }),
        client.invalidateQueries({ queryKey: ["workspace", scope] }),
      ]),
  });
}

/** The live price connection in plain words. */
// eslint-disable-next-line react-refresh/only-export-components -- the same words on Home
export function livePriceWords(feed: FeedMonitorStatus["feed"]): { text: string; level: string } {
  switch (feed.state) {
    case "STREAMING":
      return { text: "Connected, prices arriving", level: "ok" };
    case "CONNECTED_IDLE":
      return { text: "Connected, waiting for the first price", level: "ok" };
    case "CONNECTED_STALE":
      return { text: "Connected, no new price just now", level: "info" };
    case "CONNECTED_UNSUBSCRIBED":
      return { text: "Connected, but following no share", level: "warn" };
    case "CONNECTING":
    case "RECONNECTING":
      return { text: "Connecting…", level: "warn" };
    case "SWITCHED_OFF":
      return { text: "Turned off", level: "off" };
    case "DISABLED":
      return { text: "Off in the server's own settings", level: "off" };
    case "MISCONFIGURED":
      return { text: "The server has no Upstox access token", level: "fail" };
    default:
      return { text: "Not connected", level: "fail" };
  }
}

const EVERY = [15, 30, 60, 120, 360, 720, 1440];
const everyWords = (minutes: number) =>
  minutes < 60
    ? `${String(minutes)} minutes`
    : minutes === 60
      ? "hour"
      : minutes === 1440
        ? "day"
        : minutes % 60 === 0
          ? `${String(minutes / 60)} hours`
          : `${String(minutes)} minutes`;

type Feed = NonNullable<ReturnType<typeof useIntelligenceFeeds>["inventory"]["data"]>[number];
const plain = (value: string) =>
  value === "NOT_ALLOWLISTED"
    ? "not approved for this server"
    : value === "NETWORK_DISABLED"
      ? "external access off"
      : value.toLowerCase().replaceAll("_", " ");
const when = (value: string | null) => (value ? istWhen(value) : "never");

function LivePrices({ status }: { status: FeedMonitorStatus }) {
  const { feed, persistence: saved } = status;
  const save = useSourceSetting(LIVE);
  const [open, setOpen] = useState(false);
  const words = livePriceWords(feed);
  const on = feed.enabled && feed.state !== "SWITCHED_OFF";
  return (
    <>
      <tr aria-label="Source Live prices (Upstox)">
        <td>
          <AuditedSwitch
            name="Live prices (Upstox)"
            on={on}
            disabled={!feed.enabled}
            why="The server's own settings keep live prices off."
            explain={
              on
                ? "Prices on every screen stop changing and keep the time of their last change. Price warnings for your holdings wait too. OMEGA has its own price feed and is not affected."
                : "AuraTrade connects to Upstox again within a few seconds. Outside market hours no new price arrives."
            }
            pending={save.isPending}
            error={save.error?.message ?? null}
            onConfirm={(reason, _, done) => {
              save.mutate({ patch: { enabled: !on }, reason }, { onSuccess: done });
            }}
          />
        </td>
        <td>
          <strong>Live prices (Upstox)</strong>
          <div className="oc-muted">Prices while the market is open</div>
        </td>
        <td className={`oc-text-${words.level}`}>{words.text}</td>
        <td>{feed.lastTickAt ? relative(feed.lastTickAt) : "—"}</td>
        <td>All the time</td>
        <td className="ops-actions">
          <button
            type="button"
            className="ops-btn"
            aria-expanded={open}
            aria-label="Details of Live prices (Upstox)"
            onClick={() => {
              setOpen(!open);
            }}
          >
            Details
          </button>
        </td>
      </tr>
      {open && (
        <tr>
          <td />
          <td colSpan={5}>
            <dl className="ops-facts">
              <dt>Shares followed</dt>
              <dd>{fmt(feed.activeSubscriptions)}</dd>
              <dt>Price changes received</dt>
              <dd>
                {fmt(feed.receivedTicks)} since the server started, {fmt(feed.ticksLastMinute)} in the last
                minute
              </dd>
              <dt>One-minute prices saved</dt>
              <dd>
                {fmt(saved.persistedCount)}
                {saved.failureCount > 0 && `, ${fmt(saved.failureCount)} could not be saved`}
                {saved.lastError && ` (${saved.lastError})`}
              </dd>
              <dt>Connected at</dt>
              <dd>{when(feed.lastConnectedAt)}</dd>
              <dt>Last disconnected</dt>
              <dd>{when(feed.lastDisconnectedAt)}</dd>
              <dt>Last problem</dt>
              <dd>{feed.lastError ?? "none"}</dd>
            </dl>
          </td>
        </tr>
      )}
    </>
  );
}

function SourceRow({
  feed,
  look,
  aside,
  check,
}: {
  feed: Feed;
  look: string | null;
  aside: boolean;
  check: ReturnType<typeof useIntelligenceFeeds>["action"];
}) {
  const save = useSourceSetting(feed.id);
  const [open, setOpen] = useState(false);
  const scheduled = feed.enabled !== null && feed.intervalMinutes !== null;
  const on = feed.enabled === true;
  const every = feed.intervalMinutes ?? 60;
  return (
    <Fragment>
      <tr aria-label={`Source ${feed.name}`}>
        <td>
          {scheduled ? (
            <AuditedSwitch
              name={feed.name}
              on={on}
              disabled={!feed.controllable && !on}
              why="This source is not approved on this server."
              explain={
                on
                  ? "AuraTrade stops collecting from it. What is stored stays."
                  : `AuraTrade collects from it every ${everyWords(every)}.`
              }
              pending={save.isPending}
              error={save.error?.message ?? null}
              onConfirm={(reason, _, done) => {
                save.mutate({ patch: { enabled: !on }, reason }, { onSuccess: done });
              }}
            />
          ) : (
            <span className="oc-muted">—</span>
          )}
        </td>
        <td>
          <strong>{feed.name}</strong>
          <div className="oc-muted">
            {plain(feed.type)} · {feed.region}
          </div>
        </td>
        <td>
          {scheduled && !on ? <span className="oc-text-off">Off</span> : plain(feed.health)}
          {look && <div className="oc-text-warn">{look}</div>}
          {aside && (
            <div
              className="oc-muted"
              title="Kept, but not used: the source does not confirm when an item became public."
            >
              {fmt(feed.quarantinedCount)} items set aside
            </div>
          )}
        </td>
        <td>{feed.lastSuccess ? relative(feed.lastSuccess) : "never"}</td>
        <td>
          {scheduled ? (
            <select
              aria-label={`How often to check ${feed.name}`}
              value={every}
              disabled={save.isPending}
              onChange={(e) => {
                save.mutate({
                  patch: { intervalMinutes: Number(e.target.value) },
                  reason: "Interval changed in Operations Center",
                });
              }}
            >
              {[...new Set([...EVERY, every])]
                .sort((a, b) => a - b)
                .map((m) => (
                  <option key={m} value={m}>
                    Every {everyWords(m)}
                  </option>
                ))}
            </select>
          ) : (
            <span className="oc-muted">When a page asks</span>
          )}
          {save.isError && (
            <div role="alert" className="oc-text-fail">
              Not changed. {save.error.message}
            </div>
          )}
        </td>
        <td className="ops-actions">
          {feed.controllable && scheduled && (
            <button
              type="button"
              className="ops-btn"
              aria-label={`Check ${feed.name} now`}
              disabled={check.isPending || feed.health === "RUNNING" || feed.health === "RATE_LIMITED"}
              onClick={() => {
                check.mutate({ id: feed.id });
              }}
            >
              Check now
            </button>
          )}
          <button
            type="button"
            className="ops-btn"
            aria-expanded={open}
            aria-label={`Details of ${feed.name}`}
            onClick={() => {
              setOpen(!open);
            }}
          >
            Details
          </button>
        </td>
      </tr>
      {open && (
        <tr>
          <td />
          <td colSpan={5}>
            <dl className="ops-facts">
              <dt>Permission</dt>
              <dd>{plain(feed.readiness)}</dd>
              <dt>Last try</dt>
              <dd>{when(feed.lastAttempt)}</dd>
              <dt>Last success</dt>
              <dd>{when(feed.lastSuccess)}</dd>
              <dt>Tries again</dt>
              <dd>{feed.retryAt ? istWhen(feed.retryAt) : "no wait"}</dd>
              <dt>Newest item</dt>
              <dd>{when(feed.lastEventSeen)}</dd>
              <dt>Last check</dt>
              <dd>
                {fmt(feed.observedCount ?? 0)} seen, {fmt(feed.newCount ?? 0)} new
              </dd>
              <dt>Kept</dt>
              <dd>
                {fmt(feed.storedCount)} stored, {fmt(feed.quarantinedCount)} set aside
              </dd>
              <dt>Where it comes from</dt>
              <dd>
                <a href={feed.sourceReference} target="_blank" rel="noreferrer">
                  {feed.sourceReference}
                </a>
              </dd>
            </dl>
          </td>
        </tr>
      )}
    </Fragment>
  );
}

const EXCHANGE_JOB = "exchange-rss-poll";
const EXCHANGE_NAME = "NSE and BSE announcements";
/** The feeds the exchange job reads. The monitor could read them too, but only one reader should. */
const EXCHANGE = ["NSE_ANNOUNCEMENTS", "NSE_RESULTS", "NSE_ACTIONS", "BSE_ANNOUNCEMENTS"];

/** The exchange feeds, collected together by one job, with that job's own switch. */
function ExchangeRow({
  job,
  feeds,
  holds,
}: {
  job: ScheduledJobView;
  feeds: Feed[];
  holds: ReturnType<typeof useJobHolds>;
}) {
  const run = useRunJobNow();
  const [open, setOpen] = useState(false);
  const hold = holds.of(job.name);
  const last = job.lastRun;
  const good = [last, ...job.history].find((r) => r && r.status !== "FAILED" && r.finishedAt);
  return (
    <Fragment>
      <tr aria-label={`Source ${EXCHANGE_NAME}`}>
        <td>
          {holds.missing ? (
            <span className="oc-muted">—</span>
          ) : (
            <JobSwitch name={job.name} hold={hold} ready={holds.ready} />
          )}
        </td>
        <td>
          <strong>{EXCHANGE_NAME}</strong>
          <div className="oc-muted">Collected together by the job {job.name}</div>
        </td>
        <td>
          {hold?.active ? (
            <span className="oc-text-off">Off</span>
          ) : job.status === "RUNNING" ? (
            "checking now"
          ) : last ? (
            <span className={tone(last.status)}>
              {last.status === "SUCCEEDED" ? "ok" : statusWords(last.status).toLowerCase()}
            </span>
          ) : (
            "not run yet"
          )}
        </td>
        <td>{good?.finishedAt ? relative(good.finishedAt) : "never"}</td>
        <td>{job.schedule.words}</td>
        <td className="ops-actions">
          <button
            type="button"
            className="ops-btn"
            aria-label={`Check ${EXCHANGE_NAME} now`}
            disabled={run.isPending || job.status === "RUNNING"}
            onClick={() => {
              run.mutate(job.name);
            }}
          >
            Check now
          </button>
          <button
            type="button"
            className="ops-btn"
            aria-expanded={open}
            aria-label={`Details of ${EXCHANGE_NAME}`}
            onClick={() => {
              setOpen(!open);
            }}
          >
            Details
          </button>
          {run.isError && (
            <div role="alert" className="oc-text-fail">
              Not started. {run.error.message}
            </div>
          )}
        </td>
      </tr>
      {open && (
        <tr>
          <td />
          <td colSpan={5}>
            <dl className="ops-facts">
              <dt>What is read</dt>
              <dd>{feeds.map((f) => f.name).join(", ")}</dd>
              <dt>Last run</dt>
              <dd>{last ? istWhen(last.finishedAt ?? last.startedAt) : "never"}</dd>
              <dt>Result</dt>
              <dd>{last?.detail ?? "none"}</dd>
              <dt>Next run</dt>
              <dd>
                {hold?.active && hold.untilTurnedOn
                  ? "not until turned on"
                  : job.schedule.nextRun
                    ? istWhen(job.schedule.nextRun)
                    : "none planned"}
              </dd>
            </dl>
          </td>
        </tr>
      )}
    </Fragment>
  );
}

/** Every source in one list: what it is, whether it works, and its switch (ADR 0094). */
export function SourceList() {
  const { inventory, action } = useIntelligenceFeeds();
  const market = useFeedMonitorStatus();
  const { settings, error: limitsError } = useLimits();
  const [term, setTerm] = useState("");
  const [only, setOnly] = useState(false);
  const look = (f: Feed): string | null => {
    if (f.retryAt) return `waits until ${istWhen(f.retryAt)}`;
    if (f.enabled !== true) return null;
    if (/fail|error|limited|stale|degraded/i.test(f.health)) return "needs a look";
    if (!f.lastSuccess) return "no success yet";
    if (minutesSince(f.lastSuccess) >= settings.feedHours * 60)
      return `no success for ${String(settings.feedHours)} hours`;
    return null;
  };
  const dashboard = useJobsDashboard();
  const holds = useJobHolds();
  const exchangeJob = dashboard.data?.jobs.find((j) => j.name === EXCHANGE_JOB);
  const all = inventory.data ?? [];
  const byJob = all.filter((f) => EXCHANGE.includes(f.id) && f.enabled !== true);
  // Their own switches say "off" while the job collects them, so the job's row stands for them.
  const feeds = exchangeJob || !dashboard.isSuccess ? all.filter((f) => !byJob.includes(f)) : all;
  const exchangeLook =
    !!exchangeJob &&
    !holds.of(EXCHANGE_JOB)?.active &&
    exchangeJob.status !== "RUNNING" &&
    (!exchangeJob.lastRun || exchangeJob.lastRun.status !== "SUCCEEDED");
  const showExchange =
    byJob.length > 0 &&
    (!only || exchangeLook) &&
    `${EXCHANGE_NAME} ${byJob.map((f) => f.name).join(" ")}`
      .toLowerCase()
      .includes(term.trim().toLowerCase());
  const shown = feeds
    .filter(
      (f) => (!only || look(f)) && `${f.name} ${f.id}`.toLowerCase().includes(term.trim().toLowerCase()),
    )
    .sort((a, b) => (settings.attentionFirst ? Number(!!look(b)) - Number(!!look(a)) : 0));
  return (
    <>
      <div className="ops-row">
        <input
          type="search"
          className="ops-input"
          aria-label="Find a source"
          placeholder="Find a source"
          value={term}
          onChange={(e) => {
            setTerm(e.target.value);
          }}
        />
        <label className="ops-check">
          <input
            type="checkbox"
            checked={only}
            onChange={(e) => {
              setOnly(e.target.checked);
            }}
          />
          Only those that need a look
        </label>
        <button
          type="button"
          className="ops-btn"
          disabled={inventory.isFetching}
          onClick={() => {
            void inventory.refetch();
            void market.refetch();
            void dashboard.refetch();
          }}
        >
          Refresh
        </button>
        {shown.length > 0 && (
          <a
            className="ops-btn"
            download="data-sources.json"
            href={
              "data:application/json;charset=utf-8," +
              encodeURIComponent(
                JSON.stringify({ exportedAt: new Date().toISOString(), sources: shown }, null, 2),
              )
            }
          >
            Save list
          </a>
        )}
      </div>
      {limitsError && <p role="alert">Your alert limits could not be read, so the usual ones are used.</p>}
      {inventory.isError && <p role="alert">The list of news and data sources is unavailable.</p>}
      {market.isError && <p role="alert">The live price status is unavailable.</p>}
      {byJob.length > 0 && dashboard.isError && !dashboard.data && (
        <p role="alert">The state of the NSE and BSE news is unavailable.</p>
      )}
      {action.isError && <p role="alert">The check did not start. {action.error.message}</p>}
      <div className="ops-scroll">
        <table className="ops-table" aria-label="Data sources">
          <thead>
            <tr>
              <th>On</th>
              <th>Source</th>
              <th>State</th>
              <th>Last success</th>
              <th>How often</th>
              <th aria-label="Actions" />
            </tr>
          </thead>
          <tbody>
            {market.data && !only && "live prices (upstox)".includes(term.trim().toLowerCase()) && (
              <LivePrices status={market.data} />
            )}
            {showExchange && exchangeJob && <ExchangeRow job={exchangeJob} feeds={byJob} holds={holds} />}
            {shown.map((f) => (
              <SourceRow
                key={f.id}
                feed={f}
                look={look(f)}
                aside={f.quarantinedCount >= settings.quarantine}
                check={action}
              />
            ))}
          </tbody>
        </table>
      </div>
      {inventory.isPending && <p className="oc-muted">Loading sources…</p>}
      {only && shown.length === 0 && !(showExchange && exchangeJob) && inventory.data && (
        <p className="oc-muted">No source needs a look.</p>
      )}
    </>
  );
}
