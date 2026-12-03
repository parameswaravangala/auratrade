import type { DiscoveryView, SelectionEvaluation, StockOverview } from "@/api/schemas";
import { factorLabel, patternLabel } from "./patterns";

/** "relative-strength@1.1.0" → "relative-strength". */
export const strategyId = (ref: string) => ref.split("@")[0] ?? ref;

/** Display names for the built-in strategies; anything new shows its id. */
const STRATEGY_NAMES: Record<string, string> = {
  "momentum-breakout": "Momentum Breakout",
  "pullback-20ema": "EMA Pullback",
  "relative-strength": "Relative Strength",
  "high-52w-momentum": "52 Week High",
  "relative-strength-v2": "Relative Strength v2",
};
export const strategyName = (ref: string) => STRATEGY_NAMES[strategyId(ref)] ?? strategyId(ref);

export type FactorRow = {
  id: string;
  name: string;
  score: number;
  /** Share of the factor weights, as a percentage. */
  weightPct: number;
  /** Points this factor adds to the discovery score. */
  contribution: number;
  evidence: string;
};

/**
 * The discovery score split by factor. DiscoveryScorer computes sum(score x weight) / sum(weight),
 * so each factor contributes score x weight / sum(weight); the parts add up to the score.
 */
export function factorRows(o: StockOverview): FactorRow[] {
  const factors = o.discovery?.factors ?? [];
  const total = factors.reduce((s, f) => s + f.weight, 0);
  if (total <= 0) return [];
  return factors.map((f) => ({
    id: f.id,
    name: factorLabel(f.id),
    score: f.score,
    weightPct: (f.weight / total) * 100,
    contribution: (f.score * f.weight) / total,
    evidence: f.evidence,
  }));
}

/** The highest-scoring evaluation that passed and carries a trade plan, if any. */
export function bestPlan(o: StockOverview) {
  return (
    o.evaluations
      .filter((e) => e.status === "PASSED" && e.plan != null)
      .sort((a, b) => b.score - a.score)[0] ?? null
  );
}

/** Plan levels as fractions of the entry trigger. These are plan levels, not forecasts. */
export function planLevels(plan: NonNullable<SelectionEvaluation["plan"]>) {
  const first = plan.targets[0];
  return {
    downside: plan.trigger > 0 ? (plan.trigger - plan.stop) / plan.trigger : null,
    upside: first && plan.trigger > 0 ? (first.price - plan.trigger) / plan.trigger : null,
    rewardRisk: first ? first.rMultiple : null,
  };
}

/** Required conditions that failed, per strategy: what stands between the share and a pass. */
export function riskFactors(o: StockOverview, n = 3): string[] {
  return o.evaluations
    .flatMap((e) =>
      e.conditions
        .filter((c) => c.required && c.outcome === "FAIL")
        .map((c) => `${strategyName(e.strategy)}: ${c.description.toLowerCase()} (${c.threshold})`),
    )
    .slice(0, n);
}

/** Position in the discovery list (1-based), or null when the share is not in it. */
export function discoveryRank(d: DiscoveryView | undefined, symbol: string): number | null {
  if (!d) return null;
  const i = d.candidates.findIndex((c) => c.symbol === symbol);
  return i < 0 ? null : i + 1;
}

/** Close-to-close change of the last session, as a fraction. */
export function sessionChange(o: StockOverview): { abs: number; pct: number } | null {
  const prev = o.previousBar?.close;
  if (prev == null || prev === 0) return null;
  const abs = o.lastBar.close - prev;
  return { abs, pct: abs / prev };
}

export type Change = { tone: "up" | "down" | "flat"; text: string };

/** Facts about the last session, all computed from stored candles and today's evaluation. */
export function todaysChanges(o: StockOverview): Change[] {
  const out: Change[] = [];
  const change = sessionChange(o);
  if (change) {
    out.push({
      tone: change.abs >= 0 ? "up" : "down",
      text: `Closed ${change.abs >= 0 ? "up" : "down"} ${Math.abs(change.pct * 100).toFixed(2)}% at ₹${o.lastBar.close.toFixed(2)}`,
    });
  }
  const vol = o.discovery?.volumeRatio20d;
  if (vol != null) {
    out.push({ tone: vol >= 1.5 ? "up" : "flat", text: `Volume ${vol.toFixed(2)}x the 20-day average` });
  }
  o.discovery?.patterns.forEach((p) => {
    out.push({ tone: "up", text: `${patternLabel(p)} pattern detected` });
  });
  const passed = o.evaluations.filter((e) => e.status === "PASSED").length;
  if (o.evaluations.length > 0) {
    out.push({
      tone: passed > 0 ? "up" : "flat",
      text: `Strategy alignment ${passed}/${o.evaluations.length}`,
    });
  }
  return out.slice(0, 5);
}

/** Other discovered shares with a pattern in common, best score first; else the top others. */
export function similar(d: DiscoveryView | undefined, o: StockOverview, n = 4) {
  if (!d) return [];
  const own = new Set(o.discovery?.patterns ?? []);
  const others = d.candidates.filter((c) => c.symbol !== o.symbol);
  const shared = others.filter((c) => c.strategyPatterns.some((p) => own.has(p)));
  return (shared.length > 0 ? shared : others).slice(0, n);
}
