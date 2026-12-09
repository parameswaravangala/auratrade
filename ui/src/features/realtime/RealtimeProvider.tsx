import { useEffect, useState, type ReactNode } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { RealtimeContext } from "./realtime-context";
import { RealtimePrices } from "./realtime-prices";

/** Explicit UI opt-in until the backend stream and market-data rights are validated. */
export function RealtimeProvider({ children }: { children: ReactNode }) {
  const queryClient = useQueryClient();
  const [store] = useState(
    () =>
      new RealtimePrices(() => {
        // Events are hints. Refetch through existing authenticated APIs, never infer a state change.
        for (const queryKey of [
          ["recommendation-activity"],
          ["recommendation-history"],
          ["canonical-recommendations"],
          ["notifications"],
          ["discovery"],
          ["selection"],
          ["market", "opportunities"],
          ["intraday-opportunities"],
          ["intraday-opportunity-context"],
        ]) {
          void queryClient.invalidateQueries({ queryKey }, { cancelRefetch: false });
        }
      }),
  );
  const enabled = import.meta.env.VITE_REALTIME_ENABLED === "true";
  useEffect(() => {
    if (!enabled || typeof EventSource === "undefined") return;
    store.start();
    return () => {
      store.stop();
    };
  }, [enabled, store]);
  return <RealtimeContext.Provider value={enabled ? store : null}>{children}</RealtimeContext.Provider>;
}
