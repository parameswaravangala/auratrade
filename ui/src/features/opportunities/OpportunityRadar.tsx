import { useState } from "react";
import { useIntradayOpportunities, useIntradayOpportunityContext } from "@/api/queries";
import type { IntradayOpportunity, OpportunityContextBundle } from "@/api/schemas";
import { Panel } from "@/components/Panel";
import { Empty, ErrorState, Loading } from "@/components/States";

const money = (value: number) => new Intl.NumberFormat("en-IN", { maximumFractionDigits: 2 }).format(value);
const time = (value: string) =>
  new Intl.DateTimeFormat("en-IN", {
    dateStyle: "medium",
    timeStyle: "medium",
    timeZone: "Asia/Kolkata",
  }).format(new Date(value));

/** Live candidate queue with a shared, point-in-time evidence view for every selected instrument. */
export function OpportunityRadar() {
  const [selected, setSelected] = useState<number | null>(null);
  const [state, setState] = useState("ALL");
  const list = useIntradayOpportunities(state === "ALL" ? undefined : state);
  const context = useIntradayOpportunityContext(selected);
  const selectedOpportunity = list.data?.find((item) => item.id === selected) ?? null;

  return (
    <div className="grid gap-4">
      <Panel
        title="Opportunity radar"
        badge={<span className="tag tag-b">Live research queue</span>}
        aside="Refreshes every 5 seconds"
      >
        <div className="flex flex-wrap items-center gap-2 p-3">
          {["ALL", "DISCOVERED", "QUALIFIED", "CONFIRMED", "INVALIDATED", "EXPIRED"].map((item) => (
            <button
              key={item}
              type="button"
              aria-pressed={state === item}
              onClick={() => {
                setState(item);
              }}
              className={`rounded-lg border px-3 py-1.5 text-xs transition ${
                state === item ? "border-a/50 bg-a/10 text-a" : "border-line text-tx2 hover:bg-s2"
              }`}
            >
              {item === "ALL" ? "All states" : item.replaceAll("_", " ")}
            </button>
          ))}
        </div>
        {list.isPending && <Loading label="Loading intraday opportunities" />}
        {list.error && (
          <ErrorState
            error={list.error}
            onRetry={() => {
              void list.refetch();
            }}
          />
        )}
        {list.data && list.data.length === 0 && (
          <Empty title="No intraday opportunities yet">
            Signals will appear here when the live candle engine detects a setup.
          </Empty>
        )}
        {list.data && list.data.length > 0 && (
          <div className="overflow-x-auto">
            <table className="w-full min-w-[760px] text-left text-sm">
              <thead className="text-[10px] tracking-wider text-tx3 uppercase">
                <tr className="border-y border-line">
                  <th className="px-4 py-2">Instrument</th>
                  <th className="px-3 py-2">Signal</th>
                  <th className="px-3 py-2">Detected (IST)</th>
                  <th className="px-3 py-2 text-right">Score</th>
                  <th className="px-3 py-2 text-right">Relative volume</th>
                  <th className="px-3 py-2">Lifecycle</th>
                </tr>
              </thead>
              <tbody>
                {list.data.map((item) => (
                  <OpportunityRow
                    key={item.id}
                    item={item}
                    active={selected === item.id}
                    onSelect={() => {
                      setSelected(item.id);
                    }}
                  />
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Panel>
      {selectedOpportunity && (
        <Panel
          title={`${selectedOpportunity.symbol} · evidence dossier`}
          badge={<span className="tag">{selectedOpportunity.signalType.replaceAll("_", " ")}</span>}
          aside={time(selectedOpportunity.candleTime)}
        >
          <div className="grid gap-4 p-4">
            <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
              <Metric label="Close at signal" value={money(selectedOpportunity.close)} />
              <Metric label="Observed VWAP" value={money(selectedOpportunity.observedVwap)} />
              <Metric label="Reference" value={money(selectedOpportunity.referencePrice)} />
              <Metric label="Relative volume" value={`${selectedOpportunity.relativeVolume.toFixed(2)}×`} />
            </div>
            <p className="m-0 rounded-lg border border-line bg-s2 p-3 text-sm text-tx2">
              {selectedOpportunity.rationale}
            </p>
            {context.isPending && <Loading label="Loading point-in-time evidence" />}
            {context.error && (
              <ErrorState
                error={context.error}
                onRetry={() => {
                  void context.refetch();
                }}
              />
            )}
            {context.data && <EvidenceView bundle={context.data} />}
          </div>
        </Panel>
      )}
      <p className="m-0 px-1 text-xs text-tx3">
        Research candidates only. Scores are signal-engine scores, not probabilities or buy recommendations.
        Missing or stale evidence is shown explicitly; no paper order is created from this screen.
      </p>
    </div>
  );
}

function OpportunityRow({
  item,
  active,
  onSelect,
}: {
  item: IntradayOpportunity;
  active: boolean;
  onSelect: () => void;
}) {
  return (
    <tr className={`border-b border-line/70 transition ${active ? "bg-a/10" : "hover:bg-s2/70"}`}>
      <td className="px-4 py-3">
        <button type="button" onClick={onSelect} className="text-left">
          <span className="block font-semibold text-tx">{item.symbol}</span>
          <span className="block max-w-[220px] truncate text-xs text-tx3">{item.name}</span>
        </button>
      </td>
      <td className="px-3 py-3 text-xs text-tx2">{item.signalType.replaceAll("_", " ")}</td>
      <td className="px-3 py-3 text-xs text-tx2">{time(item.candleTime)}</td>
      <td className="num px-3 py-3 text-right text-tx">{item.score}</td>
      <td className="num px-3 py-3 text-right text-tx">{item.relativeVolume.toFixed(2)}×</td>
      <td className="px-3 py-3">
        <span className="tag">{item.state}</span>
      </td>
    </tr>
  );
}

function Metric({ label, value }: { label: string; value: string }) {
  return (
    <div className="rounded-lg border border-line bg-s2 p-3">
      <div className="text-[10px] tracking-wider text-tx3 uppercase">{label}</div>
      <div className="num mt-1 text-base font-semibold text-tx">{value}</div>
    </div>
  );
}

function EvidenceView({ bundle }: { bundle: OpportunityContextBundle }) {
  const sections = [
    ["Sector", bundle.sector],
    ["Institutional", bundle.institutional],
    ["Fundamental", bundle.fundamental],
    ["News & events", bundle.news],
  ] as const;
  return (
    <div className="grid gap-3">
      <div className="rounded-xl border border-line p-3">
        <div className="flex items-center justify-between gap-2">
          <div className="text-xs font-semibold tracking-wider text-tx2 uppercase">
            Market regime · NIFTY 50
          </div>
          <span className="tag">{bundle.marketRegime.status}</span>
        </div>
        <div className="mt-2 flex flex-wrap items-baseline gap-3">
          <strong className="text-lg text-tx">{bundle.marketRegime.regime ?? "Not available"}</strong>
          <span className="num text-xs text-tx3">
            {bundle.marketRegime.source ?? "No eligible daily feed"}
          </span>
          <span className="num text-xs text-tx3">As of {bundle.marketRegime.asOf}</span>
        </div>
        <p className="m-0 mt-2 text-xs text-tx2">{bundle.marketRegime.evidence}</p>
      </div>
      <div className="grid gap-3 md:grid-cols-2">
        {sections.map(([title, result]) => (
          <ContextCard key={title} title={title} result={result} />
        ))}
      </div>
    </div>
  );
}

function ContextCard({ title, result }: { title: string; result: OpportunityContextBundle["sector"] }) {
  return (
    <section className="min-w-0 rounded-xl border border-line p-3">
      <div className="flex items-center justify-between gap-2">
        <h3 className="m-0 text-xs font-semibold tracking-wider text-tx2 uppercase">{title}</h3>
        <span className="tag">{result.availability}</span>
      </div>
      {result.evidence.length === 0 ? (
        <p className="m-0 mt-3 text-xs text-tx3">
          {result.unavailableReason ?? "No eligible evidence at signal time."}
        </p>
      ) : (
        <div className="mt-3 grid gap-2">
          {result.evidence.map((evidence) => (
            <div
              key={`${evidence.source}:${evidence.sourceRecordId}:${evidence.revision}`}
              className="rounded-lg bg-s2 p-2"
            >
              <div className="flex flex-wrap justify-between gap-2 text-xs">
                <strong className="text-tx">{evidence.source}</strong>
                <span className="text-tx3">
                  {evidence.timestampQuality} · {evidence.qualityStatus}
                </span>
              </div>
              <p className="m-0 mt-1 text-[11px] text-tx3">
                Available {time(evidence.sourceAvailableAt)} · revision {evidence.revision}
              </p>
              <pre className="mt-2 max-h-36 overflow-auto whitespace-pre-wrap break-words text-[11px] text-tx2">
                {pretty(evidence.payloadJson)}
              </pre>
            </div>
          ))}
        </div>
      )}
    </section>
  );
}

function pretty(payload: string) {
  try {
    return JSON.stringify(JSON.parse(payload), null, 2);
  } catch {
    return payload;
  }
}
