import { useEffect, useState, type ReactNode } from "react";
import { RealtimeContext } from "./realtime-context";
import { RealtimePrices } from "./realtime-prices";

/** Explicit UI opt-in until the backend stream and market-data rights are validated. */
export function RealtimeProvider({ children }: { children: ReactNode }) {
  const [store] = useState(() => new RealtimePrices());
  const enabled = import.meta.env.VITE_REALTIME_ENABLED === "true";
  useEffect(() => {
    if (!enabled || typeof EventSource === "undefined") return;
    store.start();
    return () => {
      store.stop();
    };
  }, [enabled, store]);
  return (
    <RealtimeContext.Provider value={enabled ? store : null}>{children}</RealtimeContext.Provider>
  );
}
