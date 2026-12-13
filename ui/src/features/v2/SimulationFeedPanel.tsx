import { useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { z } from "zod";
import { ApiError, getJson } from "@/api/client";
import { RecommendationActivityPanel } from "./RecommendationActivityPanel";
import { ReplayCapitalPanel } from "./ReplayCapitalPanel";
import { ReplayPerformancePanel } from "./ReplayPerformancePanel";
import { istWhen } from "./jobs-format";

import { scenarios, scenarioSchema, simulationEndpoint, simulationStatusSchema } from "./simulation-schema";

type Command = "full-market" | "replay" | "start" | "pause" | "resume" | "stop";

const importSchema = z.object({
  instrumentId: z.number().int().positive(),
  symbol: z.string(),
  date: z.string(),
  source: z.string(),
  minuteBars: z.number().int(),
  dailyBars: z.number().int(),
});

export function SimulationFeedPanel() {
  const client = useQueryClient();
  const [instrumentId, setInstrumentId] = useState("1");
  const [baseline, setBaseline] = useState("100");
  const [scenario, setScenario] = useState<z.infer<typeof scenarioSchema>>("BREAKOUT");
  const [speed, setSpeed] = useState(10);
  const [importSymbol, setImportSymbol] = useState("");
  const [replayDate, setReplayDate] = useState("");
  const [replaySource, setReplaySource] = useState("");
  const [execution, setExecution] = useState({
    costBps: "0",
    slippageBps: "5",
    spreadBps: "0",
    participationPct: "1",
  });
  const key = ["operations", "simulation"] as const;
  const status = useQuery({
    queryKey: key,
    queryFn: ({ signal }) => getJson(simulationEndpoint, simulationStatusSchema, { signal }),
    retry: false,
    refetchInterval: (query) => (query.state.status === "error" ? false : 1000),
  });
  const command = useMutation({
    mutationFn: (action: Command) =>
      getJson(simulationEndpoint + "/" + action, simulationStatusSchema, {
        method: "POST",
        contentType: "application/json",
        body: JSON.stringify(
          action === "start"
            ? { instrumentId: Number(instrumentId), baseline: Number(baseline), scenario, speed }
            : action === "replay"
              ? { instrumentId: Number(instrumentId), date: replayDate, source: replaySource.trim(), speed }
              : action === "full-market"
                ? { date: replayDate, speed }
                : {},
        ),
      }),
    onSuccess: async (value) => {
      client.setQueryData(key, value);
      await client.invalidateQueries({ queryKey: key });
    },
  });
  const historicalImport = useMutation({
    mutationFn: () =>
      getJson(simulationEndpoint + "/availability", importSchema, {
        method: "POST",
        contentType: "application/json",
        body: JSON.stringify({ symbol: importSymbol.trim(), date: replayDate }),
      }),
    onSuccess: (value) => {
      setInstrumentId(String(value.instrumentId));
      setReplayDate(value.date);
      setReplaySource(value.source);
    },
  });
  if (status.error instanceof ApiError && [403, 404].includes(status.error.status)) {
    return (
      <section className="oc-panel oc-span-12" aria-label="Simulation unavailable">
        <div className="oc-panel-body">
          <h2>Simulation unavailable</h2>
          <p role="status">
            {status.error.status === 403
              ? "An authorized owner account is required."
              : "Launch the backend with the simulation profile and its isolated database."}
          </p>
        </div>
      </section>
    );
  }
  const data = status.data;
  const active = data?.state === "RUNNING" || data?.state === "PAUSED";
  const valid =
    Number.isSafeInteger(Number(instrumentId)) &&
    Number(instrumentId) > 0 &&
    Number.isFinite(Number(baseline)) &&
    Number(baseline) > 0;
  return (
    <section className="oc-panel oc-span-12" aria-label="Simulation feed control">
      <header className="oc-panel-head">
        <h2>Simulation feed control</h2>
        <span className="oc-meta">SIMULATED · isolated engine run</span>
      </header>
      <div className="oc-panel-body">
        <p>
          Full-market replay evaluates recorded NIFTY 500 candles using the canonical intraday research
          pipeline. Synthetic and single-stock modes are separate experimental previews. All results stay in
          the isolated simulation database. No real orders are submitted.
        </p>
        {status.isError && <p role="alert">{status.error.message}</p>}
        {command.isError && <p role="alert">{command.error.message}</p>}
        <label>
          Instrument ID
          <input
            type="number"
            min="1"
            value={instrumentId}
            disabled={active}
            onChange={(event) => {
              setInstrumentId(event.target.value);
            }}
          />
        </label>
        <label>
          Starting price
          <input
            type="number"
            min="0.01"
            step="0.01"
            value={baseline}
            disabled={active}
            onChange={(event) => {
              setBaseline(event.target.value);
            }}
          />
        </label>
        <label>
          Scenario
          <select
            value={scenario}
            disabled={active}
            onChange={(event) => {
              const parsed = scenarioSchema.safeParse(event.target.value);
              if (parsed.success) setScenario(parsed.data);
            }}
          >
            {scenarios.map((item) => (
              <option key={item} value={item}>
                {item.replaceAll("_", " ")}
              </option>
            ))}
          </select>
        </label>
        <label>
          Playback speed
          <select
            value={speed}
            disabled={active}
            onChange={(event) => {
              setSpeed(Number(event.target.value));
            }}
          >
            {[1, 5, 10, 50, 100].map((item) => (
              <option key={item} value={item}>
                {item}
              </option>
            ))}
          </select>
        </label>
        <label>
          Historical trading date
          <input
            type="date"
            value={replayDate}
            disabled={active}
            onChange={(event) => {
              setReplayDate(event.target.value);
            }}
          />
        </label>
        <label>
          Historical stock symbol
          <input
            value={importSymbol}
            disabled={active || historicalImport.isPending}
            placeholder="RELIANCE, INFY, TCS"
            onChange={(event) => {
              setImportSymbol(event.target.value);
            }}
          />
        </label>
        <button
          type="button"
          className="oc-btn"
          disabled={
            !data ||
            active ||
            command.isPending ||
            historicalImport.isPending ||
            !replayDate ||
            !importSymbol.trim()
          }
          onClick={() => {
            historicalImport.mutate();
          }}
        >
          {historicalImport.isPending ? "Checking master data…" : "Check historical availability"}
        </button>
        {historicalImport.isError && <p role="alert">{historicalImport.error.message}</p>}
        {historicalImport.data && (
          <p role="status">
            Available in master database: {historicalImport.data.symbol} · {historicalImport.data.date} ·{" "}
            {historicalImport.data.minuteBars} minute candles · {historicalImport.data.dailyBars} EOD candle ·{" "}
            {historicalImport.data.source}
          </p>
        )}
        <label>
          Stored candle source
          <input
            value={replaySource}
            disabled={active}
            onChange={(event) => {
              setReplaySource(event.target.value);
            }}
            placeholder="Exact source in master database"
          />
        </label>
        <p>
          Speed is a maximum number of observations per processing cycle (market minutes for historical
          playback). Actual throughput depends on processing time.
        </p>
        <button
          type="button"
          className="oc-btn"
          disabled={!data || active || command.isPending || !replayDate || historicalImport.isPending}
          onClick={() => {
            command.mutate("full-market");
          }}
        >
          {command.isPending && command.variables === "full-market"
            ? "Checking all 500 stocks…"
            : "Start NIFTY 500 replay"}
        </button>
        <p>Requires complete historical membership, minute candles and a prior regime snapshot.</p>
        <div>
          {(["start", "replay", "pause", "resume", "stop"] as const).map((action) => (
            <button
              key={action}
              type="button"
              className="oc-btn"
              disabled={
                !data ||
                command.isPending ||
                historicalImport.isPending ||
                (action === "start" && (active || !valid)) ||
                (action === "replay" &&
                  (active ||
                    !Number.isSafeInteger(Number(instrumentId)) ||
                    Number(instrumentId) <= 0 ||
                    !replayDate ||
                    !replaySource.trim())) ||
                (action === "pause" && data.state !== "RUNNING") ||
                (action === "resume" && data.state !== "PAUSED") ||
                (action === "stop" && !active)
              }
              onClick={() => {
                command.mutate(action);
              }}
            >
              {action === "start" ? "Start synthetic" : action === "replay" ? "Replay history" : action}
            </button>
          ))}
        </div>
        {data && (
          <div aria-live="polite">
            <p>
              {data.state} · {data.observations.toLocaleString()}{" "}
              {data.fullMarket ? "market minutes" : "observations"} · Speed {data.speed}
            </p>
            {data.marketTime && <p>Virtual market time: {istWhen(data.marketTime)} (IST)</p>}
            {data.replaySource && (
              <p>
                HISTORICAL REPLAY · {data.replayDate} · {data.replaySource} · {data.observations}/
                {data.replayTotal} {data.fullMarket ? "market minutes" : "candles"}
              </p>
            )}
            {data.latest && (
              <p>
                {data.latest.providerKey} · ₹{data.latest.lastPrice.toFixed(2)} · {data.latest.eventTime} ·
                Volume {data.latest.cumulativeVolume?.toLocaleString() ?? "unavailable"}
              </p>
            )}
            {data.error && <p role="alert">{data.error}</p>}
            <h3>Completed candles: {data.completedCandles}</h3>
            {data.fullMarket ? (
              <>
                <progress
                  max={data.replayTotal || 375}
                  value={data.observations}
                  aria-label="Market session progress"
                />
                <h3>Canonical recommendations: {data.canonicalPublished ?? 0}</h3>
                <h3>Expired recommendations: {data.canonicalExpired ?? 0}</h3>
                <h3>Invalidated recommendations: {data.canonicalInvalidated ?? 0}</h3>
                <p>Recorded research results. Modeled outcomes are not tick triggers or actual executions.</p>
                {data.replayDate && (
                  <>
                    <fieldset>
                      <legend>Execution assumptions for both replay views</legend>
                      {(
                        [
                          ["costBps", "Costs per side (bps)"],
                          ["slippageBps", "Slippage per side (bps)"],
                          ["spreadBps", "Full spread (bps)"],
                          ["participationPct", "Bar volume limit (%)"],
                        ] as const
                      ).map(([key, label]) => (
                        <label key={key}>
                          {label}
                          <input
                            type="number"
                            value={execution[key]}
                            onChange={(event) => {
                              const value = event.target.value;
                              setExecution((current) => ({ ...current, [key]: value }));
                            }}
                          />
                        </label>
                      ))}
                    </fieldset>
                    <ReplayPerformancePanel session={data.replayDate} execution={execution} />
                    <ReplayCapitalPanel session={data.replayDate} execution={execution} />
                  </>
                )}
                <RecommendationActivityPanel simulation />
              </>
            ) : (
              <h3>Persisted research opportunities: {data.publishedOpportunities}</h3>
            )}
            {data.latestCompleted && (
              <dl className="oc-facts">
                <dt>Latest closed 1-minute candle</dt>
                <dd>{data.latestCompleted.candle.ts}</dd>
                <dt>Open / high / low / close</dt>
                <dd>
                  {[
                    data.latestCompleted.candle.open,
                    data.latestCompleted.candle.high,
                    data.latestCompleted.candle.low,
                    data.latestCompleted.candle.close,
                  ]
                    .map((price) => price.toFixed(2))
                    .join(" / ")}
                </dd>
                <dt>Volume</dt>
                <dd>{data.latestCompleted.candle.volume.toLocaleString()}</dd>
                <dt>Volume coverage</dt>
                <dd>{data.latestCompleted.volumeComplete ? "Complete" : "Incomplete"}</dd>
              </dl>
            )}
            {!data.fullMarket && (
              <>
                <h3>Experimental research plans ({data.researchPlans.length})</h3>
                {data.researchPlans.length === 0 && <p>No plan has passed the research policy yet.</p>}
                {data.researchPlans.map((plan) => (
                  <section key={plan.signalType + plan.observedAt} className="oc-alert">
                    <strong>{plan.signalType.replaceAll("_", " ")}</strong>
                    <p>
                      Entry ₹{plan.entry.toFixed(2)} · Maximum ₹{plan.maxEntry.toFixed(2)}
                    </p>
                    <p>
                      Stop ₹{plan.stop.toFixed(2)} · Target ₹{plan.target.toFixed(2)}
                    </p>
                    <p>
                      Invalidation ₹{plan.invalidation.toFixed(2)} · Rule score {plan.ruleScore}/100
                    </p>
                    <p>Observed {plan.observedAt}</p>
                    <p>Entry deadline {plan.validUntil}</p>
                    <small>Simulated, uncalibrated research evidence; consult lifecycle alerts below.</small>
                  </section>
                ))}
                <h3>Simulation lifecycle alerts ({data.alerts.length})</h3>
                {data.alerts.length === 0 && <p>No lifecycle alerts recorded yet.</p>}
                {data.alerts.map((alert) => (
                  <section key={alert.id} className="oc-alert">
                    <strong>{alert.eventType}</strong>
                    <p>
                      Opportunity #{alert.opportunityId} · {alert.marketAt}
                    </p>
                  </section>
                ))}
                <h3>Detected research signals ({data.signals.length})</h3>
                {data.signals.length === 0 && <p>No qualifying signals observed yet.</p>}
                {data.signals.map((signal) => (
                  <section key={signal.type + signal.candleTime} className="oc-alert">
                    <strong>{signal.type.replaceAll("_", " ")}</strong>
                    <p>
                      {signal.candleTime} · ₹{signal.close.toFixed(2)}
                    </p>
                    <p>
                      Rule score {signal.score}/100 · Relative volume {signal.relativeVolume.toFixed(2)}×
                    </p>
                    <p>{signal.rationale}</p>
                    <small>Simulated research candidate — not a qualified recommendation.</small>
                  </section>
                ))}
              </>
            )}
          </div>
        )}
      </div>
    </section>
  );
}
