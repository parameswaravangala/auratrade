import type { MoveNote, MoveWatch } from "@/api/schemas";
import { useMoveWatch } from "@/api/queries";
import { Panel } from "@/components/Panel";
import { Empty, ErrorState, Loading } from "@/components/States";

/** Plain-language notes, as measured in docs/research/2026-12-03-next-day-top-gainers.md. */
const NOTES: Record<MoveNote, { label: string; meaning: string }> = {
  CLOSED_AT_HIGH_AFTER_RISE: {
    label: "closed at high after rise",
    meaning:
      "Rose 4.5% or more and closed at the day's high. In the study the next-day gain came almost all in the opening gap; from the open the average was negative.",
  },
  CLOSED_NEAR_LOW: {
    label: "closed near low",
    meaning: "Closed in the bottom tenth of the day's range. In the study more often a next-day top loser.",
  },
  VOLUME_SPIKE: {
    label: "volume 3x+",
    meaning: "Volume at least 3 times the 20-session average.",
  },
};

/** The move watch (ADR 0077): likely to move a lot next session, in either direction. */
export function MoveWatchPanel() {
  const { data, error, isPending, refetch } = useMoveWatch(20);
  return (
    <Panel
      title="Move watch · likely to move, either way"
      badge={data && <span className="tag">{data.movers.length} shown</span>}
    >
      <div className="grid gap-3 p-4">
        {isPending && <Loading label="Measuring volatility" />}
        {error != null && (
          <ErrorState
            error={error}
            onRetry={() => {
              void refetch();
            }}
          />
        )}
        {data && <Body data={data} />}
      </div>
    </Panel>
  );
}

function Body({ data }: { data: MoveWatch }) {
  return (
    <>
      <p role="note" className="m-0 rounded border border-line p-2 text-sm text-tx2">
        {data.basis} Not a buy list: these shares also fill the top-loser lists.
      </p>
      <p className="m-0 text-xs text-tx3" aria-label="move watch summary">
        Session {data.asOf} · {data.evaluated} shares measured
        {data.medianVolatilityPct !== null &&
          ` · median daily volatility ${data.medianVolatilityPct.toFixed(2)}%`}
      </p>
      {data.movers.length === 0 ? (
        <Empty title="No shares measured for this session." />
      ) : (
        <div className="overflow-x-auto">
          <table className="w-full min-w-[720px] text-sm" aria-label="move watch">
            <thead className="text-left text-tx3">
              <tr>
                <th className="pb-1 font-normal">#</th>
                <th className="pb-1 font-normal">Share</th>
                <th
                  className="pb-1 text-right font-normal"
                  title="Standard deviation of the last 20 daily returns"
                >
                  Daily volatility
                </th>
                <th className="pb-1 text-right font-normal">Last session</th>
                <th className="pb-1 text-right font-normal" title="Volume against the 20-session average">
                  Volume
                </th>
                <th className="pb-1 text-right font-normal" title="0 = closed at the low, 1 = at the high">
                  Close in range
                </th>
                <th className="pb-1 pl-3 font-normal">Notes</th>
              </tr>
            </thead>
            <tbody>
              {data.movers.map((m) => (
                <tr key={m.symbol} className="border-t border-line text-tx2">
                  <td className="num py-1 text-tx3">{m.volatilityRank}</td>
                  <td className="py-1">
                    <span className="num text-tx">{m.symbol}</span> <span className="text-tx3">{m.name}</span>
                  </td>
                  <td className="num py-1 text-right text-tx">{m.volatilityPct.toFixed(2)}%</td>
                  <td className="num py-1 text-right">
                    {m.changePct > 0 ? "+" : ""}
                    {m.changePct.toFixed(2)}%
                  </td>
                  <td className="num py-1 text-right">
                    {m.volumeRatio === null ? "–" : `${m.volumeRatio.toFixed(1)}x`}
                  </td>
                  <td className="num py-1 text-right">
                    {m.closeLocation === null ? "–" : m.closeLocation.toFixed(2)}
                  </td>
                  <td className="py-1 pl-3">
                    {m.notes.map((n) => (
                      <span key={n} className="tag mr-1" title={NOTES[n].meaning}>
                        {NOTES[n].label}
                      </span>
                    ))}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {Object.keys(data.skipped).length > 0 && (
        <p className="m-0 text-xs text-tx3">
          Not measured:{" "}
          {Object.entries(data.skipped)
            .map(([reason, n]) => `${n} ${reason.replaceAll("_", " ").toLowerCase()}`)
            .join(", ")}
        </p>
      )}
    </>
  );
}
