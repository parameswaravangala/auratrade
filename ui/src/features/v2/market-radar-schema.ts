import { z } from "zod";
const quote = z.object({
  symbol: z.string(),
  price: z.number(),
  change: z.number(),
  gap: z.number(),
  since_open: z.number(),
  volume_ratio: z.number().nullable(),
  sector: z.string().optional(),
  headline: z.string().optional(),
  at_high: z.boolean(),
});
export const snapshot = z.object({
  at: z.iso.datetime(),
  state: z.string(),
  valid: z.number(),
  expected: z.number(),
  forecast: z.string(),
  alerts: z.array(z.string()),
  rows: z.array(quote),
  review: z.array(
    z.object({
      day: z.string(),
      symbol: z.string(),
      gain: z.number(),
      rank: z.number().nullable(),
      reason: z.string(),
    }),
  ),
  signalRank: z.unknown().optional(),
  momentum: z.unknown().optional(),
  phase3: z.unknown().optional(),
  pulse: z.unknown().optional(),
  intelligence: z.unknown().optional(),
  scorecard: z.unknown().optional(),
  lab: z.unknown().optional(),
  learning: z.unknown().optional(),
  experiment: z.object({ paired: z.number(), mean_hits: z.record(z.string(), z.number()) }).optional(),
});
