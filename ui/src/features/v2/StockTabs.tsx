import { Link } from "@tanstack/react-router";
import { type ReactNode, useState } from "react";
import { ApiError } from "@/api/client";
import type { StockOverview } from "@/api/schemas";
import { istDayMonth, istHm } from "@/lib/time";
import { num, pct } from "./patterns";
import {
  type Figures,
  newsRows,
  recent,
  useCompany,
  useFilings,
  useOmegaView,
  useOptions,
  usePeers,
  useRanks,
  yearly,
} from "./stock-research";

const crore = (v: number | null) =>
  v == null ? "—" : `₹${v.toLocaleString("en-IN", { maximumFractionDigits: 0 })} cr`;
const whole = (v: number | null) =>
  v == null ? "—" : v.toLocaleString("en-IN", { maximumFractionDigits: 0 });
const when = (at: string) => `${istDayMonth(new Date(at))}, ${istHm(new Date(at))}`;
const words = (s: string | null) => {
  const t = (s ?? "").replaceAll("_", " ").replace(/\b(fii|dii)\b/g, (x) => x.toUpperCase());
  return t.charAt(0).toUpperCase() + t.slice(1);
};
const tone = (v: number | null) => (v == null || v === 0 ? "" : v > 0 ? "up" : "down");

function Box({ title, note, children }: { title: string; note?: string; children: ReactNode }) {
  return (
    <section className="sd-card" aria-label={title}>
      <header className="sd-card-head">
        <h2>{title}</h2>
        {note && <small className="sd-muted">{note}</small>}
      </header>
      {children}
    </section>
  );
}

interface Query {
  isPending: boolean;
  error: Error | null;
  refetch: () => unknown;
}

/** Loading and failure look the same on every tab. A failure is never shown as "no data". */
function State({ q, what }: { q: Query; what: string }) {
  if (q.isPending) return <p className="sd-note">Loading {what}…</p>;
  if (!q.error) return null;
  if (q.error instanceof ApiError && q.error.status === 403) {
    return <p className="sd-note">Only the owner can see {what}.</p>;
  }
  return (
    <p className="sd-note" role="alert">
      Could not load {what}: {q.error.message}{" "}
      <button type="button" className="sd-load-candles" onClick={() => void q.refetch()}>
        Try again
      </button>
    </p>
  );
}

const EFFECT: Record<string, { label: string; tone: string }> = {
  good: { label: "▲ Positive", tone: "up" },
  bad: { label: "▼ Negative", tone: "down" },
  unclear: { label: "Unclear", tone: "sd-muted" },
};

export function NewsList({ symbol, limit }: { symbol: string; limit?: number }) {
  const filings = useFilings(symbol);
  const omega = useOmegaView(symbol);
  const rows = newsRows(filings.data ?? [], omega.data?.stories ?? []).slice(0, limit);
  return (
    <>
      <State q={filings} what="company news" />
      {filings.data && rows.length === 0 && (
        <p className="sd-note">No filing or story about {symbol} has been received yet.</p>
      )}
      <ul className="sd-newslist">
        {rows.map((r) => (
          <li key={`${r.at} ${r.headline} ${r.link ?? ""}`}>
            <time dateTime={r.at}>{when(r.at)}</time>
            <span>
              {r.link ? (
                <a href={r.link} target="_blank" rel="noreferrer noopener">
                  {r.headline}
                </a>
              ) : (
                r.headline
              )}
              <small className="sd-muted">{r.source}</small>
            </span>
            {r.effect && (
              <em className={EFFECT[r.effect]?.tone ?? ""}>{EFFECT[r.effect]?.label ?? r.effect}</em>
            )}
          </li>
        ))}
      </ul>
    </>
  );
}

export function NewsTab({ symbol }: { symbol: string }) {
  const company = useCompany(symbol);
  const actions = company.data?.actions ?? [];
  return (
    <div className="sd-tabgrid">
      <Box title="News and filings" note="NSE, BSE and OMEGA's news reader · Indian time">
        <NewsList symbol={symbol} />
        <p className="sd-note">
          Positive or negative is read by fixed rules from the headline or the filing. It is not a price
          forecast.
        </p>
      </Box>
      <Box title="Dividends, bonuses and splits" note="Upstox">
        <State q={company} what="company events" />
        {company.data?.missing.includes("corporate-actions") && (
          <p className="sd-note">Upstox did not answer for this part.</p>
        )}
        {company.data && !company.data.missing.includes("corporate-actions") && actions.length === 0 && (
          <p className="sd-note">None reported.</p>
        )}
        <ul className="sd-newslist">
          {actions.map((a) => (
            <li key={`${a.name ?? ""} ${a.date ?? ""}`}>
              <time>{a.date ?? "—"}</time>
              <span>
                {a.name}
                {a.amount != null && ` · ₹${num(a.amount)} per share`}
                {a.ratio && ` · ${a.ratio}`}
              </span>
            </li>
          ))}
        </ul>
      </Box>
    </div>
  );
}

/** Rows of categories against periods, with growth only between two years that follow each other. */
function Statement({ rows, unit, growth }: { rows: Figures[]; unit: string; growth?: boolean }) {
  const shown = rows.map((r) => ({ ...r, points: recent(r.points) })).filter((r) => r.points.length > 0);
  const periods = shown.reduce<string[]>(
    (a, r) => (r.points.length > a.length ? r.points.map((p) => p.period ?? "—") : a),
    [],
  );
  if (shown.length === 0) return <p className="sd-note">Upstox has no figures for this company.</p>;
  return (
    <div className="sd-scroll">
      <table className="sd-table">
        <thead>
          <tr>
            <th>{unit}</th>
            {periods.map((p) => (
              <th key={p}>{p}</th>
            ))}
          </tr>
        </thead>
        <tbody>
          {shown.map((r) => (
            <tr key={r.category}>
              <td>{words(r.category)}</td>
              {periods.map((p) => {
                const i = r.points.findIndex((x) => x.period === p);
                const g = growth && i >= 0 ? yearly(r.points, i) : null;
                return (
                  <td key={p}>
                    {i < 0 ? "—" : num(r.points[i]?.value, 2)}
                    {g != null && <small className={tone(g)}> {pct(g)}</small>}
                  </td>
                );
              })}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

export function FundamentalsTab({ symbol }: { symbol: string }) {
  const q = useCompany(symbol);
  const c = q.data;
  if (!c) {
    return (
      <Box title="Fundamentals">
        <State q={q} what="company figures" />
      </Box>
    );
  }
  const gone = (part: string) =>
    c.missing.includes(part) ? <p className="sd-note">Upstox did not answer for this part.</p> : null;
  const kind = `₹ crore, ${c.statementType ?? "yearly"}`;
  const old = c.income.some((r) => recent(r.points).length < r.points.length);
  return (
    <div className="sd-tabgrid">
      <Box title="About the company" note={c.sector ?? undefined}>
        {gone("profile") ?? <p className="sd-note">{c.about ?? "No description available."}</p>}
        <p>
          Market value <b>{crore(c.marketCapCrore)}</b>
        </p>
      </Box>
      <Box title="Key ratios" note="Company against its sector">
        {gone("key-ratios") ??
          (c.ratios.length === 0 ? (
            <p className="sd-note">Upstox has no ratios for this company.</p>
          ) : (
            <table className="sd-table">
              <thead>
                <tr>
                  <th>Ratio</th>
                  <th>{symbol}</th>
                  <th>Sector</th>
                </tr>
              </thead>
              <tbody>
                {c.ratios.map((r) => (
                  <tr key={r.name}>
                    <td>{r.name}</td>
                    <td>{r.company ?? "—"}</td>
                    <td>{r.sector ?? "—"}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          ))}
      </Box>
      <Box title="Sales and profit" note={kind}>
        {gone("income-statement") ?? <Statement rows={c.income} unit="Year ended" growth />}
        {old && (
          <p className="sd-note">Older years are left out: Upstox has none for the years just before.</p>
        )}
      </Box>
      <Box title="Assets and debts" note={kind}>
        {gone("balance-sheet") ?? (
          <Statement
            unit="Year ended"
            rows={[
              {
                category: "total_assets",
                points: c.balance.map((b) => ({ period: b.period, value: b.assets })),
              },
              {
                category: "total_liabilities",
                points: c.balance.map((b) => ({ period: b.period, value: b.liabilities })),
              },
            ]}
          />
        )}
      </Box>
      <Box title="Cash flow" note={kind}>
        {gone("cash-flow") ?? <Statement rows={c.cashFlow} unit="Year ended" />}
      </Box>
      <Box title="Who owns the shares" note="Percent of all shares">
        {gone("share-holdings") ?? <Statement rows={c.holdings} unit="%" />}
      </Box>
    </div>
  );
}

const RATIOS = ["P/E", "P/B", "ROE"];

export function PeersTab({ symbol }: { symbol: string }) {
  const q = usePeers(symbol);
  const day = q.data?.find((p) => p.self)?.asOf;
  return (
    <Box
      title="Peer comparison"
      note={day ? `Prices at the close of ${day} · company figures from Upstox` : undefined}
    >
      <State q={q} what="similar companies" />
      {q.data?.length === 1 && <p className="sd-note">Upstox lists no competitors of {symbol} on NSE.</p>}
      {q.data && (
        <div className="sd-scroll">
          <table className="sd-table">
            <thead>
              <tr>
                <th>Company</th>
                <th>Market value</th>
                <th>Close</th>
                <th>1 day</th>
                <th>20 days</th>
                <th>60 days</th>
                {RATIOS.map((r) => (
                  <th key={r}>{r}</th>
                ))}
              </tr>
            </thead>
            <tbody>
              {q.data.map((p) => {
                const same = p.asOf === day;
                return (
                  <tr key={p.symbol} className={p.self ? "sd-self" : undefined}>
                    <td title={p.name ?? undefined}>
                      {p.self ? (
                        <b>{p.symbol}</b>
                      ) : (
                        <Link to="/v2/stocks/$symbol" params={{ symbol: p.symbol }}>
                          {p.symbol}
                        </Link>
                      )}
                    </td>
                    <td>{crore(p.marketCapCrore)}</td>
                    <td>{same ? num(p.close) : "—"}</td>
                    {[p.day, p.days20, p.days60].map((v, i) => (
                      <td key={i} className={same ? tone(v) : ""}>
                        {same ? pct(v) : "—"}
                      </td>
                    ))}
                    {RATIOS.map((r) => (
                      <td key={r}>{p.ratios[r] ?? "—"}</td>
                    ))}
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
    </Box>
  );
}

export function OptionsTab({ symbol }: { symbol: string }) {
  const [expiry, setExpiry] = useState<string | null>(null);
  const q = useOptions(symbol, expiry);
  const d = q.data;
  const pcr = d?.callOpenInterest ? (d.putOpenInterest ?? 0) / d.callOpenInterest : null;
  const near = d?.strikes.reduce<number | null>(
    (best, s) =>
      best === null || Math.abs(s.strike - (d.spot ?? 0)) < Math.abs(best - (d.spot ?? 0)) ? s.strike : best,
    null,
  );
  return (
    <Box
      title="Options"
      note={d?.expiry ? `Share price ₹${num(d.spot)} · read at ${istHm(new Date(d.readAt))}` : undefined}
    >
      <State q={q} what="options" />
      {d && !d.expiry && (
        <p className="sd-note">
          {symbol} has no options. NSE offers them on a limited number of larger shares only.
        </p>
      )}
      {d?.expiry && (
        <>
          <div className="sd-optionhead">
            <label>
              Expiry{" "}
              <select
                value={d.expiry}
                onChange={(e) => {
                  setExpiry(e.target.value);
                }}
              >
                {d.expiries.map((x) => (
                  <option key={x}>{x}</option>
                ))}
              </select>
            </label>
            <span>
              Open puts for each open call <b>{pcr === null ? "—" : num(pcr)}</b>
            </span>
            <span>
              Lot <b>{whole(d.lotSize)}</b>
            </span>
          </div>
          <div className="sd-scroll">
            <table className="sd-table sd-options">
              <thead>
                <tr>
                  <th>Call open</th>
                  <th>Change</th>
                  <th>Call price</th>
                  <th>Strike</th>
                  <th>Put price</th>
                  <th>Change</th>
                  <th>Put open</th>
                </tr>
              </thead>
              <tbody>
                {d.strikes.map((s) => (
                  <tr key={s.strike} className={s.strike === near ? "sd-self" : undefined}>
                    <td>{whole(s.call.openInterest)}</td>
                    <td className={tone(s.call.change)}>{whole(s.call.change)}</td>
                    <td>{num(s.call.price)}</td>
                    <td>
                      <b>{num(s.strike)}</b>
                    </td>
                    <td>{num(s.put.price)}</td>
                    <td className={tone(s.put.change)}>{whole(s.put.change)}</td>
                    <td>{whole(s.put.openInterest)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <p className="sd-note">
            The highlighted row is nearest to the share price. For information only: AuraTrade does not trade
            options.
          </p>
        </>
      )}
    </Box>
  );
}

export function IntelligenceTab({ symbol, o }: { symbol: string; o: StockOverview | undefined }) {
  const q = useOmegaView(symbol);
  const ranks = useRanks(symbol);
  const v = q.data;
  const reason = (v?.live ?? v?.morning)?.headline;
  const good = v?.stories.filter((s) => s.effect === "good").length ?? 0;
  const bad = v?.stories.filter((s) => s.effect === "bad").length ?? 0;
  const passed = o?.evaluations.filter((e) => e.status === "PASSED").length ?? 0;
  return (
    <div className="sd-tabgrid">
      <Box title="What OMEGA says" note="Research, not advice">
        <State q={q} what="OMEGA's view" />
        {v && (
          <dl className="sd-metrics">
            <div>
              <dt>On the list now</dt>
              <dd>
                {v.liveAt === null
                  ? "No change since the morning list"
                  : v.live
                    ? `Yes, place ${v.live.place}`
                    : v.removed
                      ? `Removed: ${v.removed}`
                      : "No"}
              </dd>
            </div>
            <div>
              <dt>Morning list {v.listSession}</dt>
              <dd>
                {v.listSession === null
                  ? "None received"
                  : v.morning
                    ? `Yes, place ${v.morning.place}`
                    : "No"}
              </dd>
            </div>
            <div>
              <dt>Forecast top ten {v.forecastSession}</dt>
              <dd>
                {v.forecastSession === null
                  ? "None received"
                  : v.forecast
                    ? `Yes, place ${v.forecast}`
                    : "No"}
              </dd>
            </div>
            <div>
              <dt>Stories read</dt>
              <dd>
                {v.stories.length} ({good} positive, {bad} negative)
              </dd>
            </div>
          </dl>
        )}
        {reason && <p className="sd-note">Reason: {reason}</p>}
      </Box>
      <Box title="Market and strategies" note={o ? `Close of ${o.asOf}` : undefined}>
        {o ? (
          <dl className="sd-metrics">
            <div>
              <dt>Market</dt>
              <dd>{o.regime ? words(o.regime.regime.toLowerCase()) : "—"}</dd>
            </div>
            <div>
              <dt>Strategies passed</dt>
              <dd>
                {o.evaluations.length
                  ? `${passed} of ${o.evaluations.length}`
                  : `Not checked (${o.selectionSkip})`}
              </dd>
            </div>
            <div>
              <dt>Discovery score</dt>
              <dd>
                {o.discovery ? `${num(o.discovery.score, 0)} of 100` : `Not scored (${o.discoverySkip})`}
              </dd>
            </div>
          </dl>
        ) : (
          <p className="sd-note">No stored prices for this share.</p>
        )}
      </Box>
      <Box title="Rank day by day" note="AuraTrade's discovery score among all scored shares">
        <State q={ranks} what="earlier ranks" />
        {ranks.data?.length === 0 && <p className="sd-note">{symbol} has not been scored yet.</p>}
        {!!ranks.data?.length && (
          <table className="sd-table">
            <thead>
              <tr>
                <th>Day</th>
                <th>Rank</th>
                <th>Score</th>
              </tr>
            </thead>
            <tbody>
              {ranks.data.map((r) => (
                <tr key={r.session}>
                  <td>{r.session}</td>
                  <td>#{r.rank}</td>
                  <td>{num(r.score, 0)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </Box>
    </div>
  );
}
