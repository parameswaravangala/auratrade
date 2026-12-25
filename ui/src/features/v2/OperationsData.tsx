import { Link } from "@tanstack/react-router";
import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { z } from "zod";
import { getJson } from "@/api/client";
import {
  useCalendarCoverage,
  useFeedMonitorStatus,
  useFreshness,
  useIndiaCpi,
  useOperationsOverview,
  useSourceAvailability,
} from "@/api/queries";
import { FreshnessView } from "@/features/calendar/DataCalendar";
import { fmt, istWhen } from "./jobs-format";

/** How new the stored and the live prices are. */
export function PriceFreshness() {
  const fresh = useFreshness();
  const feed = useFeedMonitorStatus();
  const n = feed.data?.nifty500;
  return (
    <>
      <FreshnessView query={fresh} />
      {n && (
        <p className="oc-muted">
          NIFTY 500 live list: {fmt(n.constituents)} shares, {fmt(n.mappedSubscriptions)} followed live
          {n.unmappedConstituents > 0 && `, ${fmt(n.unmappedConstituents)} not matched`}. {n.detail}
        </p>
      )}
    </>
  );
}

/** Historical target for regime warm-up; missing years are not necessarily current-session blockers. */
const CALENDAR_HISTORY_TARGET = 2014;

export function CalendarHealth() {
  const coverage = useCalendarCoverage();
  const overview = useOperationsOverview().data;
  const c = coverage.data;
  const year = c ? Number(c.today.slice(0, 4)) : null;
  const missingHistory =
    c && year !== null
      ? Array.from(
          { length: Math.max(0, year - CALENDAR_HISTORY_TARGET) },
          (_, i) => CALENDAR_HISTORY_TARGET + i,
        ).filter((y) => !c.coveredYears.includes(y))
      : [];
  const affected = (overview?.alerts ?? []).filter((a) =>
    /calendar not covered|no trading calendar loaded|CalendarNotCoveredException/i.test(a.detail ?? ""),
  );

  return (
    <>
      {coverage.isPending && <p className="oc-muted">Checking loaded calendar…</p>}
      {coverage.isError && (
        <p role="alert" className="oc-text-warn">
          Calendar coverage could not be refreshed.{" "}
          {c ? "Showing the last available result." : "Coverage unknown."}
        </p>
      )}
      {c && year !== null && (
        <>
          <div className="oc-cal-summary">
            <div>
              <span className="oc-label">Loaded years</span>
              <strong>{c.coveredYears.length ? c.coveredYears.join(", ") : "None"}</strong>
            </div>
            <div>
              <span className="oc-label">Current year · {year}</span>
              <strong className={c.todayCovered ? "oc-text-ok" : "oc-text-fail"}>
                {c.todayCovered ? "Covered" : "Not covered"}
              </strong>
            </div>
            <div>
              <span className="oc-label">Next year · {year + 1}</span>
              <strong className={c.nextYearCovered ? "oc-text-ok" : "oc-text-warn"}>
                {c.nextYearCovered ? "Covered" : "Not loaded"}
              </strong>
            </div>
            <div>
              <span className="oc-label">Next trading session</span>
              <strong>{c.nextSession ?? "Unknown"}</strong>
            </div>
            <div>
              <span className="oc-label">Last closed session</span>
              <strong>{c.lastClosedSession ?? "Not known"}</strong>
            </div>
          </div>
          {!c.todayCovered && (
            <p role="alert" className="oc-text-fail">
              Current-year calendar missing. Date-dependent jobs cannot safely determine trading sessions.
            </p>
          )}
          {!c.nextYearCovered && (
            <p className="oc-text-warn">
              Load the verified NSE {year + 1} calendar before 1 January {year + 1}. Publication status must
              be checked with NSE.
            </p>
          )}
          <p className="oc-muted">
            Historical target: {CALENDAR_HISTORY_TARGET}–{year}. Missing historical years:{" "}
            {missingHistory.length ? missingHistory.join(", ") : "None"}. Historical gaps may affect
            backtesting and regime warm-up; they do not automatically block current recommendations.
          </p>
          {c.coverageWarning && <p className="oc-muted">{c.coverageWarning}</p>}
          <details>
            <summary>Loaded holidays and special sessions</summary>
            <ul className="oc-list">
              {c.years.map((y) => (
                <li key={y.year}>
                  <details>
                    <summary>
                      {y.year} · {y.tradingDays} trading days · {y.holidays.length} holidays ·{" "}
                      {y.specialSessions.length} special sessions
                    </summary>
                    <ul>
                      {y.holidays.map((d) => (
                        <li key={d.date}>
                          Closed · {d.date} · {d.name}
                        </li>
                      ))}
                      {y.specialSessions.map((d) => (
                        <li key={d.date}>
                          Special session · {d.date} · {d.name}
                        </li>
                      ))}
                    </ul>
                  </details>
                </li>
              ))}
            </ul>
          </details>
        </>
      )}
      <div className="oc-cal-actions">
        <button
          type="button"
          className="oc-btn oc-btn-quiet"
          disabled={coverage.isFetching}
          onClick={() => {
            void coverage.refetch();
          }}
        >
          Refresh calendar coverage
        </button>
        <a
          href="https://www.nseindia.in/resources/exchange-communication-holidays"
          target="_blank"
          rel="noreferrer"
        >
          Official NSE holidays
        </a>
      </div>
      <h3 className="oc-cal-subhead">Reported calendar-related job issues</h3>
      {affected.length === 0 ? (
        <p className="oc-muted">No matching calendar exceptions in the current operations alerts.</p>
      ) : (
        <ul className="oc-list">
          {affected.map((a, i) => (
            <li key={`${a.source}-${i}`}>
              <strong>{a.title}</strong>
              <p className="oc-muted oc-wrap">{a.detail}</p>
            </li>
          ))}
        </ul>
      )}
      <p className="oc-muted">
        To fix a missing year, import the official NSE circular below, then run the affected jobs again. Never
        treat an incomplete year as covered.
      </p>
    </>
  );
}

const HistoricalCoverageSchema = z.object({
  generatedAt: z.string(),
  source: z.string(),
  basis: z.string(),
  years: z.array(
    z.object({
      year: z.number(),
      expectedSessions: z.number().nullable(),
      observedSessions: z.number(),
      missingSessions: z.number(),
      unexpectedDates: z.number(),
      candleRows: z.number(),
      confirmedRows: z.number(),
      instruments: z.number(),
      status: z.string(),
    }),
  ),
});

export function PriceHistory() {
  const [requested, setRequested] = useState(false);
  const q = useQuery({
    queryKey: ["operations", "historical-coverage"],
    queryFn: ({ signal }) =>
      getJson("/api/v1/operations/historical-coverage", HistoricalCoverageSchema, { signal }),
    enabled: requested,
    staleTime: 60_000,
    refetchOnWindowFocus: false,
    refetchOnReconnect: false,
  });
  const data = q.data;
  return (
    <>
      <p className="oc-muted">
        Observed exchange sessions, not verified historical security completeness. Separate from backfill
        queue progress.
      </p>
      <button
        type="button"
        className="oc-link"
        disabled={q.isFetching}
        onClick={() => {
          if (!requested) setRequested(true);
          else void q.refetch();
        }}
      >
        {q.isFetching ? "Reading database…" : requested ? "Refresh coverage" : "Load coverage"}
      </button>
      {q.isError && <p className="oc-text-fail">Historical coverage unavailable: {q.error.message}</p>}
      {data && (
        <>
          <p className="oc-muted">
            {data.source} · {istWhen(data.generatedAt)} · {data.basis}
          </p>
          <div style={{ overflowX: "auto" }}>
            <table className="oc-table" aria-label="Historical daily candle coverage">
              <thead>
                <tr>
                  <th>Year</th>
                  <th>Expected sessions</th>
                  <th>Observed</th>
                  <th>Missing</th>
                  <th>Session coverage</th>
                  <th>Unexpected dates</th>
                  <th>Candle rows</th>
                  <th>History confirmed</th>
                  <th>Instruments</th>
                </tr>
              </thead>
              <tbody>
                {data.years.map((y) => (
                  <tr key={y.year}>
                    <td>{y.year}</td>
                    <td>{y.expectedSessions ?? "Unverified"}</td>
                    <td>{fmt(y.observedSessions)}</td>
                    <td>{y.expectedSessions === null ? "—" : fmt(y.missingSessions)}</td>
                    <td>
                      {y.expectedSessions && y.expectedSessions > 0
                        ? ((100 * y.observedSessions) / y.expectedSessions).toFixed(2) + "%"
                        : "Unverified"}
                    </td>
                    <td>{y.expectedSessions === null ? "—" : fmt(y.unexpectedDates)}</td>
                    <td>{fmt(y.candleRows)}</td>
                    <td>{fmt(y.confirmedRows)}</td>
                    <td>{fmt(y.instruments)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <p className="oc-muted">Historical eligibility and research certification remain unverified.</p>
        </>
      )}
    </>
  );
}

export function IndiaInflation() {
  const [period, setPeriod] = useState("");
  const cpi = useIndiaCpi();
  return (
    <>
      <form
        onSubmit={(event) => {
          event.preventDefault();
          cpi.mutate(period);
        }}
      >
        <label>
          Reference month{" "}
          <input
            type="month"
            required
            min="2024-01"
            value={period}
            onChange={(event) => {
              setPeriod(event.target.value);
            }}
          />
        </label>
        <button type="submit" disabled={cpi.isPending || !period}>
          {cpi.isPending ? "Loading…" : "Fetch CPI"}
        </button>
      </form>
      {cpi.isError && <p role="alert">{cpi.error.message}</p>}
      {cpi.data && (
        <dl>
          <dt>Period</dt>
          <dd>{cpi.data.period}</dd>
          <dt>CPI index (2024 = 100)</dt>
          <dd>{cpi.data.index.toFixed(2)}</dd>
          <dt>Annual inflation</dt>
          <dd>
            {cpi.data.inflationPercent === null ? "Unavailable" : `${cpi.data.inflationPercent.toFixed(2)}%`}
          </dd>
          <dt>Observed by AuraTrade</dt>
          <dd>{istWhen(cpi.data.observedAt)}</dd>
          <dt>Source</dt>
          <dd>
            <a href={cpi.data.sourceUrl} target="_blank" rel="noreferrer">
              {cpi.data.attribution}
            </a>
          </dd>
        </dl>
      )}
    </>
  );
}

export function ReleaseTimes() {
  const { pending, verify } = useSourceAvailability();
  return (
    <>
      {pending.isPending && <p>Loading source evidence…</p>}
      {pending.isError && <p role="alert">Source availability review is unavailable.</p>}
      {pending.data?.length === 0 && <p>No events awaiting release-time evidence.</p>}
      {verify.isError && <p role="alert">{verify.error.message}</p>}
      {verify.data && (
        <p role="status">
          Evidence recorded. Revised trace {verify.data.revisedTraceId} · {verify.data.assessment.stage}
        </p>
      )}
      {pending.data?.map((item) => (
        <details key={item.traceId}>
          <summary>
            {item.source} · {item.title}
          </summary>
          <p>
            <a href={item.sourceUrl} target="_blank" rel="noreferrer">
              Open publisher source
            </a>
          </p>
          <p>
            Source-reported publication{" "}
            {item.reportedPublication
              ? istWhen(item.reportedPublication)
              : (item.rawPublicationTime ?? "Unknown")}{" "}
            · First seen {istWhen(item.firstSeen)}
          </p>
          <Link to="/v2/operations/intelligence-trace" search={{ trace: item.traceId }}>
            Open event trace
          </Link>
          <form
            onSubmit={(event) => {
              event.preventDefault();
              const form = new FormData(event.currentTarget);
              const reported = form.get("released");
              const evidenceUrl = form.get("evidence");
              const reason = form.get("reason");
              if (
                typeof reported !== "string" ||
                typeof evidenceUrl !== "string" ||
                typeof reason !== "string"
              ) {
                return;
              }
              verify.mutate({
                traceId: item.traceId,
                availableAt: reported.length === 16 ? `${reported}:00+05:30` : `${reported}+05:30`,
                evidenceUrl,
                reason,
              });
            }}
          >
            <label>
              Documented public release (IST){" "}
              <input name="released" type="datetime-local" required step={1} />
            </label>
            <label>
              Publisher evidence URL{" "}
              <input name="evidence" type="url" required defaultValue={item.sourceUrl} />
            </label>
            <label>
              How the source confirms this release time <textarea name="reason" required maxLength={1000} />
            </label>
            <button type="submit" disabled={verify.isPending}>
              Record evidence and re-screen
            </button>
          </form>
        </details>
      ))}
    </>
  );
}
