import { useMe } from "@/api/queries";
import { Link } from "@tanstack/react-router";
import { Activity, ArrowUpRight, BrainCircuit, Radar, RefreshCw, ShieldCheck, Wifi } from "lucide-react";
import { useFeedMonitorStatus, useFreshness, useSelection } from "@/api/queries";
import { JobsDashboardPanel } from "./JobsDashboardPanel";

function Metric({ label, value, detail }: { label: string; value: string; detail: string }) {
  return (
    <article
      style={{
        padding: 18,
        border: "1px solid rgba(130,160,200,.2)",
        borderRadius: 14,
        background: "rgba(12,24,43,.72)",
      }}
    >
      <div style={{ fontSize: 11, letterSpacing: ".1em", color: "#93a7c2", textTransform: "uppercase" }}>
        {label}
      </div>
      <div style={{ fontSize: 28, fontWeight: 750, marginTop: 9, color: "#e7f0ff" }}>{value}</div>
      <div style={{ fontSize: 12, color: "#8fa4be", marginTop: 5 }}>{detail}</div>
    </article>
  );
}
function State({ pending, error, children }: { pending: boolean; error: boolean; children: string }) {
  return (
    <span
      style={{
        fontSize: 11,
        padding: "5px 8px",
        borderRadius: 20,
        border: "1px solid rgba(140,160,190,.25)",
        color: error ? "#ff9ca6" : pending ? "#ffd58a" : "#77e2bb",
      }}
    >
      {error ? "UNAVAILABLE" : pending ? "LOADING" : children}
    </span>
  );
}
export function V2Dashboard() {
  const owner = useMe().data?.role === "OWNER";
  const selection = useSelection(500),
    freshness = useFreshness(),
    feed = useFeedMonitorStatus();
  const count = selection.data?.shortlist.length;
  const regime = selection.data?.regime?.regime ?? "NOT AVAILABLE";
  return (
    <div
      className="healthView"
      style={{
        minHeight: "100%",
        color: "#e7f0ff",
        padding: "30px clamp(18px,3vw,44px)",
        background: "radial-gradient(ellipse at 12% 0%,rgba(25,85,130,.2),transparent 42%),#07111f",
      }}
    >
      <header
        style={{
          display: "flex",
          justifyContent: "space-between",
          alignItems: "flex-start",
          gap: 20,
          flexWrap: "wrap",
          marginBottom: 26,
        }}
      >
        <div>
          <div style={{ fontSize: 11, letterSpacing: ".18em", color: "#65d8cb", fontWeight: 800 }}>
            Workspace / Data
          </div>
          <h1 style={{ fontSize: 32, margin: "10px 0 6px", fontWeight: 750 }}>Data Health</h1>
          <p style={{ margin: 0, color: "#9db0c8" }}>
            One workspace for market context, opportunity discovery and portfolio decisions.
          </p>
        </div>
        <State
          pending={selection.isPending || freshness.isPending || feed.isPending}
          error={selection.isError && freshness.isError && feed.isError}
        >
          {"BACKEND CONNECTED"}
        </State>
      </header>
      <section
        style={{
          display: "grid",
          gridTemplateColumns: "repeat(auto-fit,minmax(190px,1fr))",
          gap: 12,
          marginBottom: 24,
        }}
      >
        <Metric
          label="Qualified opportunities"
          value={selection.isError ? "—" : selection.isPending ? "…" : String(count ?? 0)}
          detail="Backend strategy selection"
        />
        <Metric
          label="Stocks evaluated"
          value={selection.data ? String(selection.data.evaluated) : selection.isError ? "—" : "…"}
          detail="Latest selection evaluation"
        />
        <Metric
          label="Market regime"
          value={selection.data ? regime : "—"}
          detail={selection.data?.regime?.evidence ?? "No backend regime evidence"}
        />
        <Metric
          label="NIFTY 500 coverage"
          value={feed.data ? String(feed.data.nifty500.constituents) : feed.isError ? "—" : "…"}
          detail={feed.data?.nifty500.state ?? "Feed monitor status"}
        />
      </section>
      <section
        style={{
          display: "grid",
          gridTemplateColumns: "repeat(auto-fit,minmax(260px,1fr))",
          gap: 14,
          marginBottom: 24,
        }}
      >
        <article
          style={{
            padding: 18,
            border: "1px solid rgba(130,160,200,.2)",
            borderRadius: 14,
            background: "rgba(12,24,43,.72)",
          }}
        >
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
            <b>
              <Wifi size={16} style={{ display: "inline", verticalAlign: "middle", marginRight: 8 }} />
              Market data feed
            </b>
            <State pending={feed.isPending} error={feed.isError}>
              {feed.data?.feed.state ?? "FEED STATUS"}
            </State>
          </div>
          <p style={{ color: "#9db0c8", fontSize: 13 }}>
            Ticks received: {feed.data ? feed.data.feed.receivedTicks.toLocaleString("en-IN") : "—"} · Last
            minute: {feed.data ? feed.data.feed.ticksLastMinute : "—"}
          </p>
          {feed.data?.feed.lastError && (
            <p style={{ color: "#ff9ca6", fontSize: 12 }}>{feed.data.feed.lastError}</p>
          )}
        </article>
        <article
          style={{
            padding: 18,
            border: "1px solid rgba(130,160,200,.2)",
            borderRadius: 14,
            background: "rgba(12,24,43,.72)",
          }}
        >
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
            <b>
              <Activity size={16} style={{ display: "inline", verticalAlign: "middle", marginRight: 8 }} />
              Data freshness
            </b>
            <State pending={freshness.isPending} error={freshness.isError}>
              {freshness.data ? "BACKEND DATA" : "FRESHNESS"}
            </State>
          </div>
          <p style={{ color: "#9db0c8", fontSize: 13 }}>
            Latest session: {freshness.data?.latestSession ?? "—"} · Behind:{" "}
            {freshness.data?.sessionsBehind ?? "—"} sessions
          </p>
          <p style={{ color: "#9db0c8", fontSize: 12 }}>
            Source: {freshness.data?.source ?? "Not available"}
          </p>
        </article>
        <article
          style={{
            padding: 18,
            border: "1px solid rgba(130,160,200,.2)",
            borderRadius: 14,
            background: "rgba(12,24,43,.72)",
          }}
        >
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
            <b>
              <ShieldCheck size={16} style={{ display: "inline", verticalAlign: "middle", marginRight: 8 }} />
              Data integrity
            </b>
            <State pending={selection.isPending} error={selection.isError}>
              {selection.data ? "BACKEND RESPONSE" : "SELECTION API"}
            </State>
          </div>
          <p style={{ color: "#9db0c8", fontSize: 13 }}>
            Selection source: {selection.data?.source ?? "No response"} · As of: {selection.data?.asOf ?? "—"}
          </p>
        </article>
      </section>
      {owner && <JobsDashboardPanel />}
      <h2 style={{ fontSize: 16, margin: "28px 0 12px" }}>Related tools</h2>
      <section
        style={{ display: "grid", gridTemplateColumns: "repeat(auto-fit,minmax(240px,1fr))", gap: 14 }}
      >
        <Link to="/v2/intelligence-center" style={{ textDecoration: "none", color: "inherit" }}>
          <article
            style={{
              padding: 20,
              border: "1px solid rgba(88,210,190,.3)",
              borderRadius: 14,
              background: "linear-gradient(135deg,rgba(17,70,79,.48),rgba(12,24,43,.8))",
            }}
          >
            <BrainCircuit />
            <h3>
              Intelligence Center <ArrowUpRight size={15} style={{ display: "inline" }} />
            </h3>
            <p style={{ color: "#9db0c8", fontSize: 13 }}>
              Market context, intelligence signals and decision support.
            </p>
          </article>
        </Link>
        <Link to="/v2/opportunities" style={{ textDecoration: "none", color: "inherit" }}>
          <article
            style={{
              padding: 20,
              border: "1px solid rgba(88,210,190,.3)",
              borderRadius: 14,
              background: "linear-gradient(135deg,rgba(17,70,79,.48),rgba(12,24,43,.8))",
            }}
          >
            <Radar />
            <h3>
              Opportunity Radar <ArrowUpRight size={15} style={{ display: "inline" }} />
            </h3>
            <p style={{ color: "#9db0c8", fontSize: 13 }}>
              Explore ranked opportunities and strategy selection.
            </p>
          </article>
        </Link>
        <article
          style={{ padding: 20, border: "1px dashed rgba(130,160,190,.3)", borderRadius: 14, opacity: 0.8 }}
        >
          <RefreshCw />
          <h3>More tools</h3>
          <p style={{ color: "#9db0c8", fontSize: 13 }}>
            Research Lab, scoring profiles, a standalone risk cockpit, and a dedicated event-intelligence
            workspace are not yet available. These links stay unavailable until their data and controls are
            ready.
          </p>
        </article>
      </section>
      <p style={{ fontSize: 11, color: "#8fa4be", marginTop: 26 }}>
        All metrics on this dashboard are backend responses. Missing or failed APIs show as unavailable; no
        mock values are substituted.
      </p>
    </div>
  );
}
