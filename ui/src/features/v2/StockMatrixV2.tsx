import { useMemo, useState } from "react";
import { Link } from "@tanstack/react-router";
import { useDiscovery } from "@/api/queries";
import { useInstrumentInterest } from "@/features/realtime/realtime-context";
import { RealtimePriceLabel } from "@/features/realtime/RealtimePriceLabel";
import "./decision-desk-v2.css";
import "./stock-matrix-v2.css";

const metrics = [
  "discoveryScore",
  "return20d",
  "return60d",
  "relativeStrength60d",
  "volumeRatio20d",
  "rsi14",
] as const;
type Metric = (typeof metrics)[number];
const labels: Record<Metric, string> = {
  discoveryScore: "Discovery score",
  return20d: "20D return %",
  return60d: "60D return %",
  relativeStrength60d: "60D relative strength",
  volumeRatio20d: "Volume ratio",
  rsi14: "RSI 14",
};

export function StockMatrixV2() {
  const discovery = useDiscovery(100);
  const [search, setSearch] = useState("");
  const [sort, setSort] = useState<Metric>("discoveryScore");
  const [ascending, setAscending] = useState(false);
  const rows = useMemo(() => {
    const term = search.trim().toLowerCase();
    return [...(discovery.data?.candidates ?? [])]
      .filter((row) => (row.symbol + " " + row.name).toLowerCase().includes(term))
      .sort((a, b) => {
        const x = a[sort];
        const y = b[sort];
        if (x == null || y == null) return x == null ? (y == null ? 0 : 1) : -1;
        return (ascending ? x - y : y - x) || a.symbol.localeCompare(b.symbol);
      });
  }, [discovery.data, search, sort, ascending]);
  useInstrumentInterest(rows.flatMap((row) => (row.instrumentId === undefined ? [] : [row.instrumentId])));
  return (
    <main className="dd-root smx-root">
      <header className="dd-header">
        <div>
          <h1 className="dd-title">Stock Matrix</h1>
          <p className="dd-note">
            Research candidates · stored EOD factors with indicative price observations
          </p>
        </div>
        <button type="button" onClick={() => void discovery.refetch()} disabled={discovery.isFetching}>
          {discovery.isFetching ? "Refreshing…" : "Refresh research"}
        </button>
      </header>
      <section className="dd-card smx-controls" aria-label="Matrix controls">
        <label>
          Search stocks
          <input
            value={search}
            onChange={(event) => {
              setSearch(event.target.value);
            }}
            placeholder="Symbol or company"
          />
        </label>
        <label>
          Sort by
          <select
            value={sort}
            onChange={(event) => {
              const metric = metrics.find((item) => item === event.target.value);
              if (metric) setSort(metric);
            }}
          >
            {metrics.map((metric) => (
              <option key={metric} value={metric}>
                {labels[metric]}
              </option>
            ))}
          </select>
        </label>
        <button
          type="button"
          onClick={() => {
            setAscending(!ascending);
          }}
        >
          {ascending ? "Ascending" : "Descending"}
        </button>
        <span>{rows.length} shown · maximum 100 discovery candidates</span>
      </section>
      {discovery.data && (
        <p className="dd-note">
          Factors as of {discovery.data.asOf} · {discovery.data.source} · {discovery.data.evaluated} evaluated
          · {discovery.data.discovered} qualified. This is not the full NIFTY 500 universe.
        </p>
      )}
      {discovery.isPending && <p role="status">Loading research candidates…</p>}
      {discovery.isError && <p role="alert">Research unavailable: {discovery.error.message}</p>}
      {discovery.data && rows.length === 0 && <p role="status">No matching research candidates.</p>}
      {rows.length > 0 && (
        <section className="dd-card smx-table" aria-label="Stock intelligence matrix">
          <table>
            <thead>
              <tr>
                <th>Stock</th>
                <th>Price observation</th>
                {metrics.map((metric) => (
                  <th key={metric}>{labels[metric]}</th>
                ))}
                <th>Patterns</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((row) => (
                <tr key={row.symbol}>
                  <td>
                    <Link to="/v2/stocks/$symbol" params={{ symbol: row.symbol }}>
                      {row.symbol}
                    </Link>
                    <small>{row.name}</small>
                  </td>
                  <td>
                    <RealtimePriceLabel instrumentId={row.instrumentId} />
                  </td>
                  {metrics.map((metric) => (
                    <td key={metric}>{row[metric]?.toFixed(2) ?? "—"}</td>
                  ))}
                  <td>{row.strategyPatterns.join(", ") || "—"}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </section>
      )}
    </main>
  );
}
