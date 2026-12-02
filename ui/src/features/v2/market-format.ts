/** Index level with two decimals, Indian digit grouping. */
export const formatIndex = (v: number) =>
  v.toLocaleString("en-IN", { minimumFractionDigits: 2, maximumFractionDigits: 2 });

/** A percentage with its sign, for example +1.24% or -0.86%. */
export const signedPct = (v: number) => `${v >= 0 ? "+" : ""}${v.toFixed(2)}%`;
