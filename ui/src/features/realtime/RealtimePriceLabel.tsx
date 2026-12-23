import { formatPrice } from "@/lib/format";
import { istDate, istHm } from "@/lib/time";
import { useRealtimePrice } from "./realtime-context";
import { TodayChange } from "./TodayChange";

/** Indicative observation only; never substitutes for an authoritative account mark or signal. */
export function RealtimePriceLabel({ instrumentId }: { instrumentId: number | undefined }) {
  const price = useRealtimePrice(instrumentId);
  if (!price || price.price === null) return null;
  const at = price.marketTime ?? price.barStart;
  const label =
    price.status === "RECENT_UNVERIFIED"
      ? "Recent quote · unverified"
      : price.status === "DAILY_CLOSE"
        ? "Historical close"
        : "Last available";
  return (
    <small className="dd-muted" style={{ display: "block" }}>
      {formatPrice(price.price)} <TodayChange instrumentId={instrumentId} /> · {label}
      {at && (
        <>
          {" · "}
          {istDate(new Date(at))}
          {price.marketTime && ` ${istHm(new Date(at))} IST`}
        </>
      )}
    </small>
  );
}
