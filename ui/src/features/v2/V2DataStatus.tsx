import { useSelection, useFreshness, useFeedMonitorStatus } from "@/api/queries";

/** V2 provenance banner: backend health is real; legacy visual sample values remain explicitly static. */
export function V2DataStatus() {
  const selection = useSelection(500);
  const freshness = useFreshness();
  const feed = useFeedMonitorStatus();
  const backendError = selection.isError && freshness.isError && feed.isError;
  const candidates = selection.data?.shortlist.length;
  const label = backendError
    ? "BACKEND UNAVAILABLE"
    : selection.isPending
      ? "CONNECTING TO BACKEND"
      : "BACKEND DATA CONNECTED";
  return (
    <section
      aria-label="V2 data provenance"
      style={{
        display: "flex",
        flexWrap: "wrap",
        alignItems: "center",
        gap: 12,
        padding: "10px 14px",
        margin: "12px 0",
        border: "1px solid rgba(120,150,190,.28)",
        borderRadius: 10,
        background: "rgba(9,20,38,.78)",
        fontSize: 12,
      }}
    >
      <strong style={{ color: backendError ? "#ff8795" : "#64dfb5" }}>{label}</strong>
      <span>
        Opportunity selection:{" "}
        {selection.isError
          ? "UNAVAILABLE"
          : selection.isPending
            ? "LOADING"
            : (candidates ?? 0) + " backend shortlist candidates"}
      </span>
      <span>
        Market data freshness:{" "}
        {freshness.isError
          ? "UNAVAILABLE"
          : freshness.data
            ? (freshness.data.sessionsBehind ?? "?") + " sessions behind"
            : "LOADING"}
      </span>
      <span>Feed monitor: {feed.isError ? "UNAVAILABLE" : feed.data ? "CONNECTED" : "LOADING"}</span>
      <span style={{ marginLeft: "auto", fontWeight: 800, color: "#ffcb75", letterSpacing: ".06em" }}>
        STATIC / REFERENCE VISUALS
      </span>
      <small style={{ width: "100%", opacity: 0.78 }}>
        Stock cards, prices, scores, sector figures, charts and narrative still shown on this reference screen
        are illustrative static content—not live market data. Backend metrics above are fetched independently.
      </small>
      {selection.isError && (
        <small style={{ width: "100%", color: "#ff8795" }}>
          Selection API error: {selection.error instanceof Error ? selection.error.message : "Request failed"}
        </small>
      )}
    </section>
  );
}
