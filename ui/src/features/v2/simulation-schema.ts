import { z } from "zod";

export const simulationEndpoint = "/api/v1/operations/simulation";
export const scenarios = ["BREAKOUT", "BREAKDOWN", "SIDEWAYS", "VOLUME_SPIKE"] as const;
export const scenarioSchema = z.enum(scenarios);
export const simulationStatusSchema = z.object({
  state: z.enum(["STOPPED", "RUNNING", "PAUSED", "COMPLETED", "FAILED"]),
  scenario: scenarioSchema.nullable(),
  speed: z.number(),
  observations: z.number(),
  completedCandles: z.number().int(),
  publishedOpportunities: z.number().int(),
  error: z.string().nullable(),
  replaySource: z.string().nullable(),
  replayDate: z.string().nullable(),
  replayTotal: z.number().int(),
  marketTime: z.string().nullable().optional(),
  fullMarket: z.boolean().optional(),
  canonicalPublished: z.number().int().optional(),
  canonicalExpired: z.number().int().optional(),
  canonicalInvalidated: z.number().int().optional(),
  researchPlans: z.array(
    z.object({
      instrumentId: z.number(),
      signalType: z.string(),
      observedAt: z.string(),
      validUntil: z.string(),
      entry: z.coerce.number(),
      maxEntry: z.coerce.number(),
      stop: z.coerce.number(),
      target: z.coerce.number(),
      invalidation: z.coerce.number(),
      ruleScore: z.number(),
    }),
  ),
  alerts: z.array(
    z.object({
      id: z.number(),
      opportunityId: z.number(),
      eventType: z.enum(["PUBLISHED", "INVALIDATED", "EXPIRED", "STOPPED"]),
      marketAt: z.string(),
    }),
  ),
  latestCompleted: z
    .object({
      interval: z.string(),
      volumeComplete: z.boolean(),
      candle: z.object({
        ts: z.string(),
        open: z.coerce.number(),
        high: z.coerce.number(),
        low: z.coerce.number(),
        close: z.coerce.number(),
        volume: z.number(),
      }),
    })
    .nullable(),
  signals: z.array(
    z.object({
      type: z.string(),
      candleTime: z.string(),
      close: z.number(),
      relativeVolume: z.number(),
      score: z.number(),
      rationale: z.string(),
    }),
  ),
  latest: z
    .object({
      instrumentId: z.number(),
      providerKey: z.string(),
      eventTime: z.string(),
      lastPrice: z.number(),
      cumulativeVolume: z.number().nullable(),
    })
    .nullable(),
});
