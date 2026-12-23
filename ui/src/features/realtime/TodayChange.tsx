import clsx from "clsx";
import { formatPrice } from "@/lib/format";
import { istHm } from "@/lib/time";
import { useRealtimePrice } from "./realtime-context";
import { todayPct } from "./realtime-prices";

const signed = (n: number) => `${n > 0 ? "+" : ""}${n.toFixed(2)}%`;
const tone = (n: number) => (n > 0 ? "dd-up" : n < 0 ? "dd-down" : undefined);

/** Today's change against the previous close, moving with the live price. Display only. */
export function TodayChange({ instrumentId }: { instrumentId: number | undefined }) {
  const pct = todayPct(useRealtimePrice(instrumentId));
  return pct === null ? null : <span className={tone(pct)}>{signed(pct)}</span>;
}

/** Live price and today's change in one cell; says when the price is no longer current. */
export function LivePrice({ instrumentId }: { instrumentId: number | undefined }) {
  const p = useRealtimePrice(instrumentId);
  if (!p?.price) return <span className="dd-muted">no live price</span>;
  const pct = todayPct(p);
  return (
    <>
      <b>{formatPrice(p.price)}</b>{" "}
      {pct !== null && <span className={clsx(tone(pct))}>{signed(pct)} today</span>}
      {p.status !== "RECENT_UNVERIFIED" && (
        <small className="dd-muted">
          {" "}
          {p.marketTime ? `last seen ${istHm(new Date(p.marketTime))} IST` : "last close"}
        </small>
      )}
    </>
  );
}
