import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { z } from "zod";
import { getJson } from "@/api/client";
import { useInstrumentInterest } from "@/features/realtime/realtime-context";
import { RealtimePriceLabel } from "@/features/realtime/RealtimePriceLabel";
import { formatPrice } from "@/lib/format";
import { istWhen } from "./jobs-format";

const states = ["PUBLISHED", "TRIGGERED", "INVALIDATED", "EXPIRED", "WITHDRAWN", "STALE", "ALL"] as const;
const rowsSchema = z.array(
  z.object({
    id: z.number(),
    revision: z.number(),
    instrumentId: z.number(),
    symbol: z.string(),
    strategy: z.string(),
    version: z.string(),
    state: z.string(),
    rank: z.number().nullable(),
    signalSession: z.string(),
    publishedAt: z.string(),
    validUntil: z.string(),
    planRevision: z.number(),
    planJson: z.string().nullable(),
    targetPricesJson: z.string(),
    warningsJson: z.string(),
  }),
);

const price = z.union([z.number(), z.string()]).transform(Number).refine(Number.isFinite);
const planSchema = z.object({
  entry: z.union([
    price,
    z.object({ trigger: price, maxPrice: price.optional(), type: z.string().optional() }),
  ]),
  stop: price,
  maxEntry: price.optional(),
  maxHoldSessions: z.number().optional(),
  ruleScore: z.number().optional(),
});

function parse(value: string | null): unknown {
  try {
    return value === null ? null : JSON.parse(value);
  } catch {
    return null;
  }
}

export function CanonicalRecommendationsPanel({ style }: { style: "SWING" | "INTRADAY" }) {
  const [state, setState] = useState<(typeof states)[number]>("PUBLISHED");
  const query = useQuery({
    queryKey: ["canonical-recommendations", style, state],
    queryFn: ({ signal }) =>
      getJson(`/api/v1/recommendations/current?style=${style}&state=${state}`, rowsSchema, { signal }),
    refetchInterval: 5000,
  });
  const rows = query.data ?? [];
  useInstrumentInterest(rows.map((row) => row.instrumentId));
  return (
    <section className="or-panel or-canonical" aria-label="Published strategy recommendations">
      <header>
        <b>Published strategy recommendations</b>
        <label>
          State{" "}
          <select
            value={state}
            onChange={(event) => {
              setState(event.target.value as typeof state);
            }}
          >
            {states.map((value) => (
              <option key={value} value={value}>
                {value === "PUBLISHED" ? "Active" : value.toLowerCase()}
              </option>
            ))}
          </select>
        </label>
      </header>
      <p className="or-panel-note">
        Canonical strategy research · not discovery signals or approved orders. Confidence is uncalibrated.
      </p>
      {query.isPending && <p className="or-panel-note">Loading recommendations…</p>}
      {query.isError && (
        <p role="alert" className="or-panel-note">
          Recommendation service unavailable.
        </p>
      )}
      {query.isSuccess && rows.length === 0 && (
        <p className="or-panel-note">No published recommendations match this state.</p>
      )}
      <div className="or-canonical-rows">
        {rows.map((row) => {
          const result = planSchema.safeParse(parse(row.planJson));
          const plan = result.success ? result.data : undefined;
          const entry = plan && (typeof plan.entry === "number" ? plan.entry : plan.entry.trigger);
          const cap = plan && (typeof plan.entry === "number" ? plan.maxEntry : plan.entry.maxPrice);
          const targetResult = z.array(price).safeParse(parse(row.targetPricesJson));
          const targets = targetResult.success ? targetResult.data : [];
          const warnings = z.array(z.string()).safeParse(parse(row.warningsJson));
          return (
            <article className="or-canonical-row" key={row.id}>
              <div>
                <strong>
                  {row.symbol} · {row.state}
                </strong>
                <p>
                  {row.strategy} / {row.version} · rank {row.rank ?? "—"} · revision {row.revision}
                </p>
                <RealtimePriceLabel instrumentId={row.instrumentId} />
                <small>
                  Signal session {row.signalSession} · updated {istWhen(row.publishedAt)}
                </small>
              </div>
              <div>
                {plan && entry !== undefined ? (
                  <>
                    <p>
                      {typeof plan.entry !== "number" && plan.entry.type === "NEXT_OPEN"
                        ? "Entry reference"
                        : "Entry"}{" "}
                      {formatPrice(entry)}
                      {cap !== undefined ? ` · cap ${formatPrice(cap)}` : ""}
                    </p>
                    <p>
                      Stop {formatPrice(plan.stop)} · Target{" "}
                      {targets.length ? targets.map(formatPrice).join(" / ") : "Not recorded"}
                    </p>
                    <small>
                      Plan revision {row.planRevision}
                      {plan.ruleScore !== undefined ? ` · rule score ${String(plan.ruleScore)}` : ""}
                      {plan.maxHoldSessions !== undefined
                        ? ` · max hold ${String(plan.maxHoldSessions)} sessions`
                        : ""}
                    </small>
                  </>
                ) : (
                  <p>Trade plan unavailable.</p>
                )}
                <small>Valid until {istWhen(row.validUntil)}</small>
              </div>
              <div>
                {warnings.success && warnings.data.length > 0 ? (
                  <ul className="or-canonical-warnings" aria-label="Recommendation warnings">
                    {warnings.data.map((warning) => (
                      <li key={warning}>{warning.replaceAll("_", " ")}</li>
                    ))}
                  </ul>
                ) : (
                  <small>{warnings.success ? "No recorded warnings" : "Warning evidence unavailable"}</small>
                )}
                <p>
                  <a href={`/v2/alerts?recommendation=${String(row.id)}`}>View full revision history</a>
                </p>
              </div>
            </article>
          );
        })}
      </div>
      {rows.length === 100 && (
        <p className="or-panel-note">Showing the latest 100 matching recommendations.</p>
      )}
    </section>
  );
}
