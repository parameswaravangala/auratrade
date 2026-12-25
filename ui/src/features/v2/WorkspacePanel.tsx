import { useState } from "react";
import { useInfiniteQuery, useMutation, useQueryClient } from "@tanstack/react-query";
import { z } from "zod";
import { getJson } from "@/api/client";
import { useIntelligenceFeeds } from "@/api/queries";
import { istWhen } from "./jobs-format";
const endpoint = "/api/v1/operations/configuration";
const revision = z.object({
  scope: z.string(),
  revision: z.number(),
  actor: z.string(),
  changedAt: z.string(),
  reason: z.string(),
  restoredFrom: z.number().nullish(),
  settings: z.record(z.string(), z.union([z.boolean(), z.number(), z.string()])),
});
type Version = z.infer<typeof revision>;
const fields: Record<string, [string, number?, number?]> = {
  economy: ["World Bank economy"],
  topic: ["GDELT topic"],
  lookbackHours: ["Headline lookback in hours", 1, 72],
  articleLimit: ["Articles per check", 1, 50],
  autoTrain: ["Enable automatic training"],
  cadenceDays: ["Days between experiments", 1, 7],
  lookbackDays: ["Calendar days of history", 60, 730],
  minimumInstruments: ["Minimum instruments per day", 1, 5000],
  minimumSamples: ["Minimum labeled samples", 30, 365],
  holdoutPct: ["Holdout percentage", 15, 40],
  initialCapital: ["Starting capital (₹)", 1, 1000000000],
  maxPositionPct: ["Position cap (%)", 1, 100],
  slippageBps: ["Slippage (basis points)", 0, 1000],
  atrTenths: ["ATR multiple (tenths)", 1, 100],
  riskBps: ["Risk per position (basis points)", 1, 500],
  maxPositions: ["Maximum positions", 1, 100],
  maxHold: ["Maximum holding sessions", 1, 252],
  costs: ["Include costs"],
  regime: ["Use regime filter"],
  minimumRuns: ["Minimum runs to fit a model", 10, 500],
  historyRuns: ["History per job (runs)", 10, 1000],
  deviations: ["Slow threshold (standard deviations)", 1, 6],
  feedHours: ["Hours since last successful feed poll", 1, 8760],
  quarantine: ["Show items set aside from (count)", 1, 1000000],
  pipelineMinutes: ["Pipeline duration in minutes", 1, 1440],
  minimumTrades: ["Minimum out-of-sample trades", 0, 1000000],
  longRunMinutes: ["Active job age in minutes", 1, 10080],
  attentionFirst: ["Show flagged records first"],
  enabled: ["Enable scheduled collection"],
  intervalMinutes: ["Minutes between polls", 15, 1440],
};

const options: Record<string, Record<string, string>> = {
  economy: {
    WLD: "World",
    IND: "India",
    USA: "United States",
    CHN: "China",
    GBR: "United Kingdom",
    JPN: "Japan",
  },
  topic: {
    INFLATION: "Inflation",
    ENERGY: "Energy",
    TRADE: "Trade",
    TECHNOLOGY: "Technology",
    MONETARY_POLICY: "Monetary policy",
  },
};
const groups: Record<string, Record<string, string[]>> = {
  monitoring: {
    "Review thresholds": [
      "feedHours",
      "quarantine",
      "pipelineMinutes",
      "longRunMinutes",
      "minimumTrades",
      "attentionFirst",
    ],
    "Job runtime analysis": ["historyRuns", "minimumRuns", "deviations"],
  },
  discovery: {
    "Annual consumer price inflation": ["economy"],
    "Global headline discovery": ["topic", "lookbackHours", "articleLimit"],
  },
  learning: {
    "Training and validation": [
      "lookbackDays",
      "minimumInstruments",
      "minimumSamples",
      "holdoutPct",
      "cadenceDays",
      "autoTrain",
    ],
  },
  backtests: {
    "Portfolio simulation": [
      "initialCapital",
      "maxPositionPct",
      "slippageBps",
      "atrTenths",
      "riskBps",
      "maxPositions",
      "maxHold",
      "regime",
      "costs",
    ],
  },
};
const descriptions: Record<string, string> = {
  monitoring:
    "Flag records across Operations and set how much history to use for runtime analysis. These settings do not change trading decisions.",
  discovery:
    "Select a World Bank inflation series and a GDELT headline topic. Set each schedule separately. Records awaiting confirmation of source availability remain quarantined.",
  backtests:
    "Apply this preset in Backtest Studio before submitting a simulation. 20 tenths equals 2 ATR. 50 basis points equals 0.5%. Existing runs are unchanged.",
  "live-prices":
    "Live prices from Upstox. Where the server's own settings keep them off, they cannot be turned on here.",
  learning:
    "Train a research model on completed observations. The scheduler checks hourly when server jobs are enabled. Each policy can create one snapshot per day. No model is deployed.",
};
const label = (key: string) => fields[key]?.[0] ?? key;
const fmt = (key: string, v: unknown) =>
  options[key]?.[String(v)] ?? (typeof v === "boolean" ? (v ? "On" : "Off") : String(v));
/** One group of settings: its values, a change with a reason, and every earlier version. */
export function SettingsPanel({ scope }: { scope: string }) {
  return (
    <section className="jobTools workspace">
      <Editor scope={scope} allowed setBusy={() => undefined} />
    </section>
  );
}

/** The switches of Data have the same history; here a schedule can be read back and restored. */
export function SourceSchedules() {
  const [scope, setScope] = useState("live-prices");
  const { inventory } = useIntelligenceFeeds();
  const sources = inventory.data?.filter((f) => f.intervalMinutes !== null && f.enabled !== null) ?? [];
  const [busy, setBusy] = useState(false);
  return (
    <section className="jobTools workspace">
      <label>
        Source
        <select
          disabled={busy}
          value={scope}
          onChange={(e) => {
            setScope(e.target.value);
          }}
        >
          <option value="live-prices">Live prices (Upstox)</option>
          {sources.map((f) => (
            <option key={f.id} value={f.id}>
              {f.name}
            </option>
          ))}
        </select>
      </label>
      {inventory.isError && (
        <p role="alert">
          The list of sources is unavailable.{" "}
          <button
            onClick={() => {
              void inventory.refetch();
            }}
          >
            Try again
          </button>
        </p>
      )}
      <Editor
        key={scope}
        scope={scope}
        allowed={scope === "live-prices" || sources.some((f) => f.id === scope && f.controllable)}
        setBusy={setBusy}
      />
    </section>
  );
}
function Editor({
  scope,
  allowed,
  setBusy,
}: {
  scope: string;
  allowed: boolean;
  setBusy: (v: boolean) => void;
}) {
  const client = useQueryClient();
  const queryKey = ["workspace", scope];
  const history = useInfiniteQuery({
    queryKey,
    initialPageParam: 0,
    queryFn: ({ pageParam, signal }) =>
      getJson(
        endpoint + "?scope=" + encodeURIComponent(scope) + (pageParam ? "&before=" + String(pageParam) : ""),
        z.array(revision),
        { signal },
      ),
    getNextPageParam: (last) =>
      last.length === 20 && (last[19]?.revision ?? 0) > 1 ? last[19]?.revision : undefined,
    refetchInterval: 30000,
  });
  const versions = history.data?.pages.flat() ?? [];
  const head = versions[0];
  const [base, setBase] = useState<Version>();
  const [draft, setDraft] = useState<Record<string, boolean | number | string>>({});
  const [restore, setRestore] = useState<number>();
  const [reason, setReason] = useState("");
  function reset() {
    setBase(undefined);
    setDraft({});
    setRestore(undefined);
    setReason("");
    setBusy(false);
  }
  const save = useMutation({
    mutationFn: (change: object) =>
      getJson(endpoint, revision, {
        method: "POST",
        contentType: "application/json",
        body: JSON.stringify(change),
      }),
    onSuccess: async () => {
      await Promise.all([
        client.invalidateQueries({ queryKey }),
        client.invalidateQueries({ queryKey: ["thresholds"] }),
        client.invalidateQueries({ queryKey: ["reliability"] }),
        client.invalidateQueries({ queryKey: ["experiments"] }),
        client.invalidateQueries({ queryKey: ["backtest-preset"] }),
        client.invalidateQueries({ queryKey: ["operations", "intelligence-feeds"] }),
        client.invalidateQueries({ queryKey: ["marketdata", "feed-status"] }),
      ]);
      reset();
    },
    onError: () => {
      void history.refetch();
    },
  });
  if (!head)
    return (
      <p role="status">
        {history.isPending ? "Loading versions…" : "Configuration unavailable."}{" "}
        <button
          onClick={() => {
            void history.refetch();
          }}
        >
          Refresh
        </button>
      </p>
    );
  const original = base ?? head;
  const values = { ...original.settings, ...draft };
  const changed = Object.keys(values).filter((k) => values[k] !== original.settings[k]);
  const stale = original.revision !== head.revision;
  const insufficient = Number(values.minimumSamples) >= Number(values.lookbackDays);
  const invalidWindow = insufficient || Number(values.minimumRuns) > Number(values.historyRuns);
  const blocked = scope !== "monitoring" && !allowed && values.enabled === true;
  return (
    <>
      <p>
        {descriptions[scope] ??
          (allowed
            ? "Changes apply to future collection cycles. Running polls continue."
            : "Scheduling is restricted on this server. You can save an interval while collection is off.")}
      </p>
      <form
        data-config-draft={base ? "true" : "false"}
        aria-busy={save.isPending}
        onSubmit={(e) => {
          e.preventDefault();
          if (
            !history.isError &&
            !invalidWindow &&
            !save.isPending &&
            !blocked &&
            !stale &&
            changed.length &&
            reason.trim().length >= 3
          )
            save.mutate({
              scope,
              expectedRevision: original.revision,
              reason: reason.trim(),
              ...(restore ? { restoreRevision: restore } : { settings: values }),
            });
        }}
      >
        <fieldset disabled={save.isPending}>
          <div className="jobLine">
            <strong>Current · v{head.revision}</strong>
            <p>
              {head.actor} · {istWhen(head.changedAt)}
            </p>
            <button
              type="button"
              onClick={() => {
                void history.refetch();
              }}
            >
              Refresh
            </button>
          </div>
          {history.isError && <p role="alert">Unable to refresh versions. Retry before publishing.</p>}
          {stale && (
            <p role="alert">A newer version is available. Discard this draft to load v{head.revision}.</p>
          )}
          {restore && <h3>Review rollback to v{restore}</h3>}
          {Object.entries(groups[scope] ?? { "Collection schedule": ["intervalMinutes", "enabled"] }).map(
            ([title, keys]) => (
              <div className="settingGroup" key={title}>
                <h3>{title}</h3>
                <div className="limitsGrid">
                  {keys
                    .filter((k) => k in values)
                    .map((key) => {
                      const value = values[key];
                      const choices = options[key];
                      if (choices)
                        return (
                          <label key={key}>
                            {label(key)}
                            <select
                              value={String(value)}
                              disabled={!!restore}
                              onChange={(e) => {
                                setBusy(true);
                                setBase(original);
                                save.reset();
                                setDraft({ ...draft, [key]: e.target.value });
                              }}
                            >
                              {Object.entries(choices).map(([v, n]) => (
                                <option value={v} key={v}>
                                  {n}
                                </option>
                              ))}
                            </select>
                          </label>
                        );
                      const [, min, max] = fields[key] ?? [];
                      const toggle = typeof value === "boolean";
                      return (
                        <label key={key}>
                          {label(key)}
                          <input
                            disabled={
                              !!restore || (key === "enabled" && !allowed && !original.settings.enabled)
                            }
                            type={toggle ? "checkbox" : "number"}
                            required={!toggle}
                            min={min}
                            max={max}
                            checked={toggle ? value : undefined}
                            value={toggle ? undefined : value}
                            onChange={(e) => {
                              setBusy(true);
                              setBase(original);
                              save.reset();
                              setDraft({
                                ...draft,
                                [key]: toggle
                                  ? e.target.checked
                                  : e.target.value === ""
                                    ? ""
                                    : Number(e.target.value),
                              });
                            }}
                          />
                        </label>
                      );
                    })}
                </div>
              </div>
            ),
          )}
          {base && (
            <>
              <div className="changes">
                {changed.map((k) => (
                  <p key={k}>
                    {label(k)} · {fmt(k, original.settings[k])} →{" "}
                    <strong>{values[k] === "" ? "Required" : fmt(k, values[k])}</strong>
                  </p>
                ))}
                {!changed.length && <p>Matches the current version.</p>}
              </div>
              <div className="jobLine">
                <input
                  placeholder="Reason for change"
                  aria-label="Reason for change"
                  required
                  minLength={3}
                  maxLength={240}
                  value={reason}
                  onChange={(e) => {
                    setReason(e.target.value);
                  }}
                />
                <button
                  type="submit"
                  disabled={
                    invalidWindow ||
                    history.isError ||
                    blocked ||
                    stale ||
                    !changed.length ||
                    reason.trim().length < 3
                  }
                >
                  {save.isPending ? "Saving…" : restore ? "Confirm rollback" : "Publish changes"}
                </button>
                <button
                  type="button"
                  onClick={() => {
                    reset();
                    save.reset();
                  }}
                >
                  Discard draft
                </button>
              </div>
            </>
          )}
          {invalidWindow && (
            <p role="alert">
              {insufficient
                ? "Choose more calendar days than labeled samples."
                : "History must cover the minimum runs."}
            </p>
          )}
          {blocked && <p role="alert">This source cannot be enabled on this server.</p>}
          {save.isError && <p role="alert">Save failed. {save.error.message}</p>}
          {save.isSuccess && (
            <p role="status">
              Published v{save.data.revision} · {save.data.actor}
            </p>
          )}
        </fieldset>
      </form>
      <details className="ops-more">
        <summary>Earlier versions</summary>
        <p>Rollback creates a new version and preserves the full history.</p>
        {versions.map((v) => (
          <div key={v.revision} className="jobEntry">
            <div>
              <strong>
                v{v.revision}
                {v.restoredFrom ? " · Restored v" + String(v.restoredFrom) : ""} · {v.reason}
              </strong>
              <p>
                {v.actor} · {istWhen(v.changedAt)}
              </p>
              <details>
                <summary>View settings</summary>
                {Object.entries(v.settings).map(([k, val]) => (
                  <p key={k}>
                    {label(k)} · {fmt(k, val)}
                  </p>
                ))}
              </details>
            </div>
            {v.revision !== head.revision &&
              (Object.keys(head.settings).some((k) => !(k in v.settings)) ? (
                <small>Earlier format · view only</small>
              ) : (
                <button
                  disabled={!!base}
                  onClick={(e) => {
                    setBase(head);
                    setDraft(v.settings);
                    setRestore(v.revision);
                    const form = e.currentTarget.closest("section")?.querySelector("form");
                    if (typeof form?.scrollIntoView === "function") form.scrollIntoView({ block: "start" });
                    setBusy(true);
                    save.reset();
                  }}
                >
                  Review v{v.revision}
                </button>
              ))}
          </div>
        ))}
        {history.hasNextPage && (
          <button
            disabled={history.isFetching}
            onClick={() => {
              void history.fetchNextPage();
            }}
          >
            Older versions
          </button>
        )}
      </details>
    </>
  );
}
