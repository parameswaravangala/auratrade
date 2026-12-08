import { createContext, useContext, useEffect, useSyncExternalStore } from "react";
import type { RealtimePrices } from "./realtime-prices";

export const RealtimeContext = createContext<RealtimePrices | null>(null);

const emptySubscribe = () => () => {};
const emptyPrice = () => undefined;

/** Stable subscription key avoids churn when polling returns equivalent instrument lists. */
export function useInstrumentInterest(ids: readonly number[]): void {
  const store = useContext(RealtimeContext);
  const key = [...new Set(ids)].sort((a, b) => a - b).join(",");
  useEffect(() => {
    if (!store || !key) return;
    return store.register(key.split(",").map(Number));
  }, [store, key]);
}

export function useRealtimePrice(id: number | undefined) {
  const store = useContext(RealtimeContext);
  return useSyncExternalStore(
    store?.subscribe ?? emptySubscribe,
    () => (id === undefined ? undefined : store?.get(id)),
    emptyPrice,
  );
}
