/** Discovery pattern ids come from selection.DiscoveryScorer; anything new falls back to "other". */
export const PATTERNS: Record<string, { label: string; color: string }> = {
  "momentum-breakout": { label: "Momentum breakout", color: "green" },
  "52w-high-momentum": { label: "52-week-high momentum", color: "green" },
  "relative-strength-leadership": { label: "Relative strength", color: "blue" },
  "volume-expansion": { label: "Volume expansion", color: "orange" },
  "pullback-continuation": { label: "Pullback continuation", color: "purple" },
  "potential-trend-reversal": { label: "Potential trend reversal", color: "slate" },
};
export const patternLabel = (id: string) => PATTERNS[id]?.label ?? id;

/** Fractions from the backend (0.034) shown as signed percentages ("+3.40%"). */
export const pct = (v: number | null | undefined, signed = true) =>
  v == null ? "—" : `${signed && v > 0 ? "+" : ""}${(v * 100).toFixed(2)}%`;
export const num = (v: number | null | undefined, digits = 2) => (v == null ? "—" : v.toFixed(digits));

/** Discovery factor ids ("momentum-20d") as words ("Momentum 20d"); pattern ids use their labels. */
export const factorLabel = (id: string) => {
  const known = PATTERNS[id]?.label;
  if (known) return known;
  const words = id.replaceAll("-", " ");
  return words.charAt(0).toUpperCase() + words.slice(1);
};
