import type { PaperSignalSnapshot } from "@/api/schemas";
import { Empty } from "@/components/States";

type SnapshotFeatures = Record<string, string | number | null>;

function snapshotFeatures(snapshot: PaperSignalSnapshot): SnapshotFeatures {
  try {
    const value: unknown = JSON.parse(snapshot.payload);
    return value && typeof value === "object" && !Array.isArray(value) ? (value as SnapshotFeatures) : {};
  } catch {
    return {};
  }
}

export function PaperSignalEvidence({ snapshots }: { snapshots: PaperSignalSnapshot[] }) {
  if (snapshots.length === 0) {
    return (
      <Empty title="No signal snapshots yet">
        <p className="m-0 text-xs">New paper BUY proposals will capture entry-time features here.</p>
      </Empty>
    );
  }
  return (
    <div className="overflow-x-auto px-4 pt-2 pb-4">
      <table className="w-full border-collapse text-xs" aria-label="Signal-time evidence">
        <thead>
          <tr className="text-left text-[11px] text-tx3">
            <th className="pr-3 pb-1 font-normal">Signal</th>
            <th className="pr-3 pb-1 font-normal">Schema</th>
            <th className="pr-3 pb-1 text-right font-normal">RSI(14)</th>
            <th className="pr-3 pb-1 text-right font-normal">Volume ratio</th>
            <th className="pr-3 pb-1 text-right font-normal">Rel. strength</th>
            <th className="pr-3 pb-1 font-normal">Market regime</th>
            <th className="pb-1 font-normal">Trade link</th>
          </tr>
        </thead>
        <tbody>
          {snapshots.map((snapshot) => {
            const features = snapshotFeatures(snapshot);
            return (
              <tr key={snapshot.orderId} className="border-t border-line">
                <td className="py-1.5 pr-3">
                  <div className="font-semibold text-tx">{snapshot.orderId}</div>
                  <div className="num text-[10px] text-tx3">
                    {snapshot.signalDate} → {snapshot.fillDate}
                  </div>
                </td>
                <td className="num pr-3 text-tx2">{snapshot.schemaVersion}</td>
                <td className="num pr-3 text-right text-tx2">
                  {typeof features.rsi14 === "number" ? features.rsi14.toFixed(1) : "—"}
                </td>
                <td className="num pr-3 text-right text-tx2">
                  {typeof features.volumeRatio20 === "number" ? features.volumeRatio20.toFixed(2) : "—"}
                </td>
                <td className="num pr-3 text-right text-tx2">
                  {typeof features.relativeStrength20 === "number"
                    ? `${(features.relativeStrength20 * 100).toFixed(2)}%`
                    : "—"}
                </td>
                <td className="pr-3 text-tx2">
                  {typeof features.marketRegime === "string" ? features.marketRegime : "UNKNOWN"}
                </td>
                <td className="text-tx2">
                  {snapshot.tradeId === null ? "Not closed" : `Trade #${String(snapshot.tradeId)}`}
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>
      <p className="mt-2 mb-0 text-[11px] text-tx3">
        Captured at signal close and retained unchanged. Rejected, expired, and unfilled proposals remain
        evidence records without a closed-trade link.
      </p>
    </div>
  );
}
