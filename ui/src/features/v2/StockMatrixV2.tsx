import { factorLabel, pct, num } from "./patterns";
import { useMemo, useState } from "react";
import { Link } from "@tanstack/react-router";
import { useQuery } from "@tanstack/react-query";
import { z } from "zod";
import { getJson } from "@/api/client";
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
const shortLabels: Record<Metric, string> = {
  discoveryScore: "Score",
  return20d: "20D",
  return60d: "60D",
  relativeStrength60d: "RS 60D",
  volumeRatio20d: "Vol ratio",
  rsi14: "RSI 14",
};
const labels: Record<Metric, string> = {
  discoveryScore: "Discovery score",
  return20d: "20D return %",
  return60d: "60D return %",
  relativeStrength60d: "60D relative strength",
  volumeRatio20d: "Volume ratio",
  rsi14: "RSI 14",
};

const matrixSchema = z.array(
  z.object({
    isin: z.string(),
    symbol: z.string(),
    name: z.string(),
    instrumentId: z.number().nullable(),
    membershipDate: z.string(),
    asOf: z.string().nullable(),
    source: z.string().nullable(),
    discoveryScore: z.number().nullable(),
    return20d: z.number().nullable(),
    return60d: z.number().nullable(),
    relativeStrength60d: z.number().nullable(),
    volumeRatio20d: z.number().nullable(),
    rsi14: z.number().nullable(),
    patternsJson: z.string(),
  }),
);

function useMatrix() {
  return useQuery({
    queryKey: ["stock-matrix"],
    queryFn: ({ signal }) => getJson("/api/v1/market/stock-matrix", matrixSchema, { signal }),
  });
}
export function StockMatrixV2() {
  const discovery = useMatrix();
  const [page, setPage] = useState(0);
  const [scoredOnly, setScoredOnly] = useState(false);
  const [search, setSearch] = useState("");
  const [sort, setSort] = useState<Metric>("discoveryScore");
  const [ascending, setAscending] = useState(false);
  const rows = useMemo(() => {
    const term = search.trim().toLowerCase();
    return [...(discovery.data ?? [])]
      .filter((row) => (row.symbol + " " + row.name).toLowerCase().includes(term))
      .filter((row) => !scoredOnly || row.discoveryScore !== null)
      .sort((a, b) => {
        const x = a[sort];
        const y = b[sort];
        if (x == null || y == null) return x == null ? (y == null ? 0 : 1) : -1;
        return (ascending ? x - y : y - x) || a.symbol.localeCompare(b.symbol);
      });
  }, [discovery.data, search, sort, ascending, scoredOnly]);
  const lastPage = Math.max(0, Math.ceil(rows.length / 50) - 1);
  const currentPage = Math.min(page, lastPage);
  const visible = rows.slice(currentPage * 50, (currentPage + 1) * 50);
  useInstrumentInterest(visible.flatMap((row) => (row.instrumentId === null ? [] : [row.instrumentId])));
  return (
    <main className="dd-root smx-root">
      <header className="dd-header">
        <div>
          <h1 className="dd-title">Stock Matrix</h1>
        </div>
        <details className="smx-info">
          <summary>Data notes</summary>
          <div>
            NIFTY 500 · Stored end-of-day factors and indicative prices.{" "}
            {discovery.data && (
              <p className="dd-note">
                Membership snapshot {discovery.data[0]?.membershipDate ?? "unavailable"} ·{" "}
                {discovery.data.filter((row) => row.instrumentId !== null).length} mapped ·{" "}
                {discovery.data.filter((row) => row.discoveryScore !== null).length} scored. Missing scores
                are not treated as zero.
              </p>
            )}
          </div>
        </details>
        <button type="button" onClick={() => void discovery.refetch()} disabled={discovery.isFetching}>
          {discovery.isFetching ? "Refreshing…" : "Refresh"}
        </button>
      </header>
      <section className="dd-card smx-controls" aria-label="Matrix controls">
        <label>
          <span className="sr-only">Search stocks</span>
          <input
            value={search}
            onChange={(event) => {
              setSearch(event.target.value);
              setPage(0);
            }}
            placeholder="Symbol or company"
          />
        </label>
        <label>
          <span className="sr-only">Sort by</span>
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
        <label>
          <input
            type="checkbox"
            checked={scoredOnly}
            onChange={(event) => {
              setScoredOnly(event.target.checked);
              setPage(0);
            }}
          />
          Scored only
        </label>
        <span className="smx-count" role="status">
          {rows.length ? currentPage * 50 + 1 : 0}–{currentPage * 50 + visible.length} of {rows.length}
        </span>
        <div className="smx-pages">
          <button
            type="button"
            disabled={currentPage === 0}
            onClick={() => {
              setPage(currentPage - 1);
            }}
          >
            Previous
          </button>
          <span>
            Page {currentPage + 1} / {lastPage + 1}
          </span>
          <button
            type="button"
            disabled={currentPage === lastPage}
            onClick={() => {
              setPage(currentPage + 1);
            }}
          >
            Next
          </button>
        </div>
      </section>
      {discovery.isPending && <p role="status">Loading research candidates…</p>}
      {discovery.isError && <p role="alert">Research unavailable: {discovery.error.message}</p>}
      {discovery.data && rows.length === 0 && <p role="status">No matching research candidates.</p>}
      {rows.length > 0 && (
        <section
          key={JSON.stringify([currentPage, sort, ascending, scoredOnly, search])}
          className="dd-card smx-table"
          aria-label="Stock intelligence matrix"
        >
          <table>
            <thead>
              <tr>
                <th>Stock</th>
                <th title="Indicative price observation">Price</th>
                {metrics.map((metric) => (
                  <th key={metric} title={labels[metric]} aria-label={labels[metric]}>
                    {shortLabels[metric]}
                  </th>
                ))}
                <th>Patterns</th>
              </tr>
            </thead>
            <tbody>
              {visible.map((row) => (
                <tr key={row.isin}>
                  <td>
                    {row.instrumentId === null ? (
                      row.symbol
                    ) : (
                      <Link to="/v2/stocks/$symbol" params={{ symbol: row.symbol }}>
                        {row.symbol}
                      </Link>
                    )}
                    <small>{row.name}</small>
                  </td>
                  <td>
                    <RealtimePriceLabel instrumentId={row.instrumentId ?? undefined} />
                  </td>
                  {metrics.map((metric) => (
                    <td key={metric}>{formatMetric(metric, row[metric])}</td>
                  ))}
                  <td>
                    {patternNames(row.patternsJson)}
                    <small>
                      {row.asOf ?? "Not scored"} · {row.source ?? "—"}
                    </small>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </section>
      )}
    </main>
  );
}

function formatMetric(metric: Metric, value: number | null) {
  return metric === "return20d" || metric === "return60d" || metric === "relativeStrength60d"
    ? pct(value)
    : num(value);
}
function patternNames(raw: string | null) {
  if (!raw) return "—";
  try {
    const a: unknown = JSON.parse(raw);
    return Array.isArray(a)
      ? a
          .filter((s): s is string => typeof s === "string")
          .map(factorLabel)
          .join(", ") || "—"
      : "—";
  } catch {
    return "Unavailable";
  }
}

export function StoredStock({ symbol }: { symbol: string }) {
  const matrix = useMatrix();
  const row = matrix.data?.find((item) => item.symbol.toUpperCase() === symbol.toUpperCase());
  return (
    <section className="sd-card">
      <Link className="sd-back" to="/v2/stock-matrix">
        Stock Matrix
      </Link>
      <h1>{symbol}</h1>
      {matrix.isPending ? (
        <p>Checking stored research…</p>
      ) : row ? (
        <>
          <h2>{row.name}</h2>
          <p className="sd-note">
            Stored research · {row.asOf ?? "Not scored"} · {row.source ?? "Source unavailable"}. Full stock
            analysis is unavailable here.
          </p>
          <dl>
            {metrics.map((key) => (
              <div className="flex justify-between gap-3 py-2" key={key}>
                <dt>{labels[key]}</dt>
                <dd>{formatMetric(key, row[key])}</dd>
              </div>
            ))}
          </dl>
          <p>Patterns · {patternNames(row.patternsJson)}</p>
        </>
      ) : (
        <p>
          {matrix.isError ? "Stored research could not be loaded." : "No stored research for this symbol."}
        </p>
      )}
    </section>
  );
}
