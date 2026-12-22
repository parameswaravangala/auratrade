import { useQuery } from "@tanstack/react-query";
import { Link } from "@tanstack/react-router";
import { useState } from "react";
import { z } from "zod";
import { getJson } from "@/api/client";
import {
  useIntelligenceFeeds,
  useIntelligencePublication,
  useSpecialistValidation,
  useValidatedIntelligenceReleases,
} from "@/api/queries";
import { istDate, istTime } from "@/lib/time";

const path = "/api/v1/operations/intelligence/traces";
const names: Record<string, string> = {
  SOURCE: "Source collection",
  NORMALIZATION: "Normalization",
  ELIGIBILITY: "Eligibility",
  SPECIALIST_DRAFT: "Specialist dispatch and draft",
  INDEPENDENT_VERIFICATION: "Independent verification",
  OPERATOR_REVIEW: "Operator review",
  AURATRADE_PUBLICATION: "AuraTrade publication",
};
const outcomes = [
  "RECEIVED",
  "NORMALIZED",
  "PRELIMINARY",
  "RUNNING",
  "RETRYABLE",
  "REVIEW_REQUIRED",
  "VERIFIED",
  "CLAIMED",
  "APPROVED",
  "REJECTED",
  "RETURNED",
  "QUARANTINED",
  "PUBLISHED",
];
const stamp = z.string().nullable();
const overview = z.object({
  asOf: z.string(),
  shadowDraftsEnabled: z.boolean(),
  stages: z.array(
    z.object({
      stage: z.string(),
      count: z.number(),
      quarantined: z.number(),
      retryable: z.number(),
      oldestWaitingSince: stamp,
    }),
  ),
  traces: z.array(
    z.object({
      traceId: z.uuid(),
      source: z.string(),
      title: z.string(),
      subject: z.string(),
      eventType: z.string(),
      firstSeenAt: z.string(),
      stage: z.string(),
      outcome: z.string(),
    }),
  ),
});
const detail = z.object({
  traceId: z.uuid(),
  subject: z.string(),
  eventType: z.string(),
  resolution: z.string(),
  provenance: z.object({
    source: z.string(),
    title: z.string(),
    canonicalUrl: z.string(),
    licence: z.string(),
    licenceUrl: z.string().nullable(),
    publisherTime: stamp,
    firstSeenAt: stamp,
    sourceAvailableAt: stamp,
  }),
  stages: z.array(
    z.object({
      name: z.string(),
      state: z.string(),
      startedAt: stamp,
      recordedAt: stamp,
      durationMs: z.number().nullable(),
      reason: z.string().nullable(),
    }),
  ),
  specialist: z
    .object({
      role: z.string(),
      model: z.string().nullable(),
      modelRunId: z.string().nullable(),
      attempts: z.number().nullable(),
      draftVersion: z.uuid().nullable(),
    })
    .nullable(),
  operator: z
    .object({
      reviewer: z.string(),
      decision: z.string().nullable(),
      reason: z.string().nullable(),
      decidedAt: stamp,
    })
    .nullable(),
  validatedRelease: z
    .object({
      summary: z.string(),
      releasedAt: z.string(),
      mode: z.string(),
      independentUrl: z.url({ protocol: /^https$/ }),
      qualificationVersion: z.string(),
    })
    .nullish(),
  evaluationUses: z
    .array(
      z.object({
        runId: z.number(),
        strategyId: z.string(),
        session: z.string(),
        evaluationAsOf: z.string(),
        evaluationStatus: z.string().optional(),
        evaluationReason: z.string().optional(),
        recommendationId: z.number().nullable(),
        revision: z.number().nullable(),
        recommendationPublishedAt: stamp,
      }),
    )
    .default([]),
  reports: z
    .array(z.object({ reportId: z.number(), session: z.string(), recordedAt: z.string() }))
    .default([]),
  riskDecisions: z
    .array(
      z.object({
        auditId: z.number(),
        recommendationId: z.number(),
        revision: z.number(),
        decidedAt: z.string(),
        outcome: z.string(),
        reason: z.string(),
        marketEvidence: z
          .object({
            expectedDailySession: stamp,
            dailySession: stamp,
            averageTradedValue: z.number().nullable(),
            minimumTradedValue: z.number().nullable(),
            latestCompleteMinute: stamp,
          })
          .nullish(),
      }),
    )
    .default([]),
  advisories: z.array(
    z.object({
      recommendationId: z.number(),
      revision: z.number(),
      recordedAt: z.string(),
    }),
  ),
});
type Filters = { day: string; source: string; stage: string; outcome: string };
const initial: Filters = { day: "", source: "", stage: "", outcome: "" };
const label = (value: string) => value.replaceAll("_", " ").toLowerCase();

function when(value: string | null): string {
  if (value === null) return "Unavailable";
  const date = new Date(value);
  return `${istDate(date)} ${istTime(date)} IST`;
}

function age(start: string, end: string): string {
  const minutes = Math.max(0, Math.floor((Date.parse(end) - Date.parse(start)) / 60_000));
  return minutes < 60
    ? `${String(minutes)}m`
    : `${String(Math.floor(minutes / 60))}h ${String(minutes % 60)}m`;
}

export function IntelligenceTraceV2({ selected }: { selected?: string }) {
  const [filters, setFilters] = useState(initial);
  const publication = useIntelligencePublication();
  const { status: validation } = useSpecialistValidation();
  const { inventory } = useIntelligenceFeeds();
  const list = useQuery({
    queryKey: ["intelligence-traces", filters],
    queryFn: ({ signal }) => {
      const query = new URLSearchParams(Object.entries(filters).filter(([, value]) => value !== ""));
      return getJson(`${path}?${query.toString()}`, overview, { signal });
    },
    refetchInterval: 15_000,
  });
  const trace = useQuery({
    queryKey: ["intelligence-trace", selected],
    queryFn: ({ signal }) => getJson(`${path}/${encodeURIComponent(selected ?? "")}`, detail, { signal }),
    enabled: selected !== undefined,
    refetchInterval: 15_000,
  });
  const preview = publication.previews.data?.some(({ traceId }) => traceId === selected) === true;
  const scheduled = inventory.data?.filter((feed) => feed.enabled).map((feed) => feed.id);

  return (
    <main className="v2-page grid gap-5 p-4">
      <header className="grid gap-2">
        <Link to="/v2/operations">Operations Center</Link>
        <h1>Event intelligence trace</h1>
        <p>
          Publication mode {publication.mode.data ? label(publication.mode.data.mode) : "unavailable"}
          {" · "}Private specialist drafts{" "}
          {list.data ? (list.data.shadowDraftsEnabled ? "on" : "off") : "unavailable"}
          {" · "}Scheduled feeds {scheduled ? scheduled.join(", ") || "none" : "unavailable"}
        </p>
        <p>
          Automatic specialist validation{" "}
          {validation.data ? (validation.data.setting.enabled ? "on" : "off") : "unavailable"}
          {validation.data && !validation.data.available ? " · dispatch unavailable" : ""}
        </p>
      </header>
      <form
        className="flex flex-wrap items-end gap-3"
        aria-label="Filter event traces"
        onSubmit={(event) => {
          event.preventDefault();
          const values = new FormData(event.currentTarget);
          const read = (key: string) => {
            const value = values.get(key);
            return typeof value === "string" ? value.trim() : "";
          };
          setFilters({
            day: read("day"),
            source: read("source"),
            stage: read("stage"),
            outcome: read("outcome"),
          });
        }}
      >
        <label className="grid gap-1">
          Seen on (IST)
          <input name="day" type="date" />
        </label>
        <label className="grid gap-1">
          Source
          <input name="source" placeholder="All sources" />
        </label>
        <label className="grid gap-1">
          Stage
          <select name="stage">
            <option value="">All stages</option>
            {Object.entries(names).map(([key, name]) => (
              <option key={key} value={key}>
                {name}
              </option>
            ))}
          </select>
        </label>
        <label className="grid gap-1">
          Outcome
          <select name="outcome">
            <option value="">All outcomes</option>
            {outcomes.map((outcome) => (
              <option key={outcome} value={outcome}>
                {label(outcome)}
              </option>
            ))}
          </select>
        </label>
        <button className="btn" type="submit">
          Apply filters
        </button>
      </form>
      {list.isPending && <p>Loading event traces…</p>}
      {list.isError && <p role="alert">Event traces are unavailable.</p>}
      {list.data && (
        <>
          <section aria-label="Stage counts" className="grid gap-2">
            <h2>Current stage counts</h2>
            <p>
              Latest recorded stage per event · {filters.day || "Last 24 hours"} ·{" "}
              {filters.source || "All sources"}
            </p>
            {list.data.stages.length === 0 ? (
              <p>No recorded events in this period.</p>
            ) : (
              <ul className="grid gap-2 md:grid-cols-3">
                {list.data.stages.map((stage) => (
                  <li className="rounded-lg border border-line2 p-3" key={stage.stage}>
                    <strong>{names[stage.stage] ?? stage.stage}</strong>
                    <p>
                      {stage.count} events · {stage.quarantined} quarantined · {stage.retryable} ready to
                      retry
                    </p>
                    <p>
                      Oldest active or waiting observation{" "}
                      {stage.oldestWaitingSince
                        ? age(stage.oldestWaitingSince, list.data.asOf)
                        : "unavailable"}
                    </p>
                  </li>
                ))}
              </ul>
            )}
          </section>
          <section aria-label="Event traces" className="grid gap-2">
            <h2>Event traces</h2>
            {list.data.traces.length === 0 ? (
              <p>No traces match these filters.</p>
            ) : (
              <ol className="grid gap-2">
                {list.data.traces.map((row) => (
                  <li className="rounded-lg border border-line2 p-3" key={row.traceId}>
                    <Link to="/v2/operations/intelligence-trace" search={{ trace: row.traceId }}>
                      {row.title}
                    </Link>
                    <p>
                      {row.source} · {row.subject} · {names[row.stage] ?? row.stage} · {label(row.outcome)} ·{" "}
                      {when(row.firstSeenAt)}
                    </p>
                  </li>
                ))}
              </ol>
            )}
          </section>
        </>
      )}
      {selected && trace.isPending && <p>Loading selected trace…</p>}
      {trace.isError && <p role="alert">The selected trace is unavailable.</p>}
      {trace.data && <TraceDetail trace={trace.data} preview={preview} />}
    </main>
  );
}

function TraceDetail({ trace, preview }: { trace: z.infer<typeof detail>; preview: boolean }) {
  const { provenance, specialist, operator } = trace;
  const { release } = useValidatedIntelligenceReleases(trace.traceId);
  const draftVersion = specialist?.draftVersion;
  const verification = trace.stages.find((stage) => stage.name === "INDEPENDENT_VERIFICATION");
  const publicationStage = trace.stages.find((stage) => stage.name === "AURATRADE_PUBLICATION");
  return (
    <section aria-label="Selected event trace" className="grid gap-3 rounded-lg border border-line2 p-4">
      <h2>{provenance.title}</h2>
      <p>
        {trace.subject} · {label(trace.eventType)} · {label(trace.resolution)}
      </p>
      <p className="break-all">Trace {trace.traceId}</p>
      {preview && <p>Active provisional preview · Awaiting specialist validation</p>}
      <dl>
        <dt>Source</dt>
        <dd>
          <a href={provenance.canonicalUrl}>{provenance.source}</a>
        </dd>
        <dt>Licence</dt>
        <dd>
          {provenance.licenceUrl ? (
            <a href={provenance.licenceUrl}>{provenance.licence}</a>
          ) : (
            provenance.licence
          )}
        </dd>
        <dt>Publisher timestamp</dt>
        <dd>{when(provenance.publisherTime)}</dd>
        <dt>Source availability</dt>
        <dd>{when(provenance.sourceAvailableAt)}</dd>
      </dl>
      <h3>Recorded stages</h3>
      <ol aria-label="Recorded stages" className="grid gap-2">
        {trace.stages.map((stage) => (
          <li className="rounded-lg border border-line2 p-3" key={stage.name}>
            <strong>
              {names[stage.name] ?? stage.name} · {label(stage.state)}
            </strong>
            <p>
              Started {when(stage.startedAt)} · Recorded {when(stage.recordedAt)} · Duration{" "}
              {stage.durationMs === null ? "unavailable" : `${String(stage.durationMs)} ms`}
            </p>
            {stage.reason && <p>{stage.reason}</p>}
          </li>
        ))}
      </ol>
      {specialist && (
        <p>
          Specialist {label(specialist.role)} · Model {specialist.model ?? "unavailable"}
          {" · "}Model run {specialist.modelRunId ?? "unavailable"} · Attempts{" "}
          {specialist.attempts ?? "unavailable"}
          {" · "}Draft {specialist.draftVersion ?? "unavailable"}
        </p>
      )}
      {operator && (
        <p>
          Operator {operator.reviewer} · {operator.decision ? label(operator.decision) : "decision pending"}
        </p>
      )}
      {verification?.state === "VERIFIED" &&
        operator?.decision === "APPROVED" &&
        draftVersion &&
        publicationStage?.state === "NOT_REQUESTED" && (
          <div>
            <button
              type="button"
              disabled={release.isPending}
              onClick={() => {
                release.mutate({ trace: trace.traceId, version: draftVersion });
              }}
            >
              Publish validated event
            </button>
            {release.isError && <p role="alert">{release.error.message}</p>}
          </div>
        )}
      {trace.validatedRelease && (
        <section aria-label="Validated release">
          <h3>Validated release</h3>
          <p>{trace.validatedRelease.summary}</p>
          <p>
            {when(trace.validatedRelease.releasedAt)} · {label(trace.validatedRelease.mode)}
            {" · "}
            <a href={trace.validatedRelease.independentUrl}>Independent evidence</a>
            {" · "}Qualification {trace.validatedRelease.qualificationVersion}
          </p>
        </section>
      )}
      <h3>Downstream evidence</h3>
      {trace.advisories.length > 0 ? (
        <ul>
          {trace.advisories.map((advisory) => (
            <li key={`${String(advisory.recommendationId)}:${String(advisory.revision)}`}>
              Recommendation {advisory.recommendationId} · Revision {advisory.revision} · Research risk
              advisory recorded {when(advisory.recordedAt)}
            </li>
          ))}
        </ul>
      ) : (
        <p>No linked research risk advisory is recorded.</p>
      )}
      <h3>Strategy evaluation and recommendation publication</h3>
      {trace.evaluationUses.length ? (
        <ul className="grid gap-2">
          {trace.evaluationUses.map((use) => (
            <li key={`${String(use.runId)}:${String(use.recommendationId)}:${String(use.revision)}`}>
              {use.strategyId} · {use.session} · Run {use.runId}
              <div>Evaluation cutoff {when(use.evaluationAsOf)}</div>
              {use.evaluationStatus && <div>Evaluation result {label(use.evaluationStatus)}</div>}
              {use.evaluationReason && <div>{use.evaluationReason}</div>}
              {use.recommendationId === null ? (
                <div>No recommendation publication was recorded for this evaluation.</div>
              ) : (
                <div>
                  Recommendation {use.recommendationId} · Revision {use.revision} · Published{" "}
                  {when(use.recommendationPublishedAt)}
                </div>
              )}
            </li>
          ))}
        </ul>
      ) : (
        <p>No evaluation has recorded this validated release.</p>
      )}
      <h3>Paper eligibility checks</h3>
      {trace.riskDecisions.length ? (
        <ul>
          {trace.riskDecisions.map((decision) => (
            <li
              key={`${String(decision.auditId)}:${String(decision.recommendationId)}:${String(decision.revision)}`}
            >
              Recommendation {decision.recommendationId} · Revision {decision.revision} ·{" "}
              {label(decision.outcome)} · {label(decision.reason)} · {when(decision.decidedAt)}
              {decision.marketEvidence && (
                <div>
                  {decision.marketEvidence.expectedDailySession && (
                    <div>
                      Daily candle {decision.marketEvidence.dailySession ?? "unavailable"} · Expected{" "}
                      {decision.marketEvidence.expectedDailySession}
                    </div>
                  )}
                  {decision.marketEvidence.averageTradedValue !== null && (
                    <div>
                      Average traded value ₹
                      {decision.marketEvidence.averageTradedValue.toLocaleString("en-IN")} · Minimum ₹
                      {decision.marketEvidence.minimumTradedValue?.toLocaleString("en-IN")}
                    </div>
                  )}
                  {decision.marketEvidence.latestCompleteMinute && (
                    <div>Latest complete minute {when(decision.marketEvidence.latestCompleteMinute)}</div>
                  )}
                </div>
              )}
            </li>
          ))}
        </ul>
      ) : (
        <p>No paper eligibility check has recorded this event.</p>
      )}
      <h3>End-of-day report evidence</h3>
      {trace.reports.length ? (
        <ul>
          {trace.reports.map((report) => (
            <li key={report.reportId}>
              Session {report.session} · Report {report.reportId} · Recorded {when(report.recordedAt)}
            </li>
          ))}
        </ul>
      ) : (
        <p>No end-of-day report has recorded this validated release.</p>
      )}
    </section>
  );
}

export function EventLineage() {
  const [day, setDay] = useState("");
  const [term, setTerm] = useState("");
  const [id, setId] = useState("");
  const { inventory } = useIntelligenceFeeds();
  const list = useQuery({
    queryKey: ["lineage", day],
    queryFn: ({ signal }) =>
      getJson(path + (day ? "?day=" + encodeURIComponent(day) : ""), overview, { signal }),
    refetchInterval: 30000,
  });
  const found =
    list.data?.traces.filter((t) =>
      Object.values(t).join(" ").toLowerCase().includes(term.trim().toLowerCase()),
    ) ?? [];
  const focus = found.find((t) => t.traceId === id) ?? found[0];
  const trace = useQuery({
    queryKey: ["intelligence-trace", focus?.traceId],
    enabled: !!focus,
    queryFn: ({ signal }) =>
      getJson(path + "/" + encodeURIComponent(focus?.traceId ?? ""), detail, { signal }),
    refetchInterval: 30000,
  });
  const d = trace.data;
  return (
    <section className="jobTools workspace">
      <h2>Event lineage</h2>
      <p>
        Follow a source document through review and downstream use. Showing up to 100 recent traces{" "}
        {day ? "for the selected day in IST" : "from the past 24 hours"}.
      </p>
      <div className="jobLine">
        <input
          type="search"
          aria-label="Search events"
          placeholder="Source, subject, outcome or trace ID"
          value={term}
          onChange={(e) => {
            setTerm(e.target.value);
          }}
        />
        <input
          type="date"
          aria-label="Event date"
          value={day}
          onChange={(e) => {
            setDay(e.target.value);
          }}
        />
        <button
          onClick={() => {
            void list.refetch();
            if (focus) void trace.refetch();
          }}
        >
          Refresh
        </button>
      </div>
      {list.isPending && <p>Loading events…</p>}
      {list.isError && <p role="alert">Event history unavailable.</p>}
      {list.isSuccess && !focus && <p>No matching events. Try another day or clear the search.</p>}
      {focus && (
        <>
          <select
            aria-label="Trace to inspect"
            value={focus.traceId}
            onChange={(e) => {
              setId(e.target.value);
            }}
          >
            {found.map((t) => (
              <option key={t.traceId} value={t.traceId}>
                {t.source} · {t.title} · {t.outcome}
              </option>
            ))}
          </select>
          {trace.isPending && <p>Loading evidence…</p>}
          {trace.isError && <p role="alert">Trace detail unavailable.</p>}
          {d && (
            <>
              <h3>{d.provenance.title}</h3>
              <p>
                {d.provenance.source} · {d.provenance.licence} · {d.subject}
              </p>
              <ol className="evidencePath">
                {d.stages.map((s) => (
                  <li key={s.name} data-state={s.state}>
                    <strong>{label(s.name)}</strong>
                    <p>{label(s.state)}</p>
                    <p>{s.reason}</p>
                  </li>
                ))}
              </ol>
              <h3>Recorded dependencies</h3>
              {d.evaluationUses.map((u, i) => (
                <p key={i}>
                  {u.strategyId} · Run {u.runId} · {u.session}{" "}
                  {u.recommendationId !== null ? "→ Recommendation " + String(u.recommendationId) : ""}
                </p>
              ))}
              {d.riskDecisions.map((r) => (
                <p key={r.auditId}>
                  Recommendation {r.recommendationId} → Risk audit {r.auditId} · {r.outcome}
                </p>
              ))}
              {d.reports.map((r) => (
                <p key={r.reportId}>
                  Report {r.reportId} · {r.session}
                </p>
              ))}
              {d.advisories.map((a) => (
                <p key={String(a.recommendationId) + "-" + String(a.revision)}>
                  Advisory {a.recommendationId} · Revision {a.revision}
                </p>
              ))}
              {!d.evaluationUses.length &&
                !d.riskDecisions.length &&
                !d.reports.length &&
                !d.advisories.length && <p>No downstream use recorded.</p>}
              <Link to="/v2/operations/intelligence-trace" search={{ trace: d.traceId }}>
                Inspect full trace and supporting evidence
              </Link>
            </>
          )}
        </>
      )}
      <h3>Global and macro coverage</h3>
      {inventory.isError && <p role="alert">Source inventory unavailable.</p>}
      {inventory.data
        ?.filter((f) => f.region === "Global" || f.type === "Macro")
        .map((f) => (
          <div className="jobEntry" key={f.id}>
            <div>
              <strong>{f.name}</strong>
              <p>
                {f.region} · {f.type}
              </p>
            </div>
            <span>
              {f.readiness === "PENDING"
                ? "Pending · no ingestion"
                : f.readiness === "NOT_ALLOWLISTED"
                  ? "Source not approved"
                  : f.readiness === "NETWORK_DISABLED"
                    ? "External access off"
                    : label(f.readiness)}
            </span>
          </div>
        ))}
    </section>
  );
}
