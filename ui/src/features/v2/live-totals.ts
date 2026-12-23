import type { PaperAccount, PaperLiveValuation } from "@/api/schemas";

export type LiveTotals = { today: number; todayPct: number; overall: number; overallPct: number };

/**
 * The whole account now: cash and every holding at its current price. Null when one holding has no price
 * or no day result, because a total that leaves one out would mislead. Trades closed today count in the
 * overall figure only.
 */
export function liveTotals(
  account: Pick<PaperAccount, "cash" | "initialCapital">,
  valuation: PaperLiveValuation | undefined,
): LiveTotals | null {
  if (!valuation) return null;
  let value = account.cash;
  let today = 0;
  for (const h of valuation.holdings) {
    if (h.currentValue == null || h.dayPnl == null) return null;
    value += h.currentValue;
    today += h.dayPnl;
  }
  const before = value - today;
  if (before <= 0 || account.initialCapital <= 0) return null;
  const overall = value - account.initialCapital;
  return {
    today,
    todayPct: (today / before) * 100,
    overall,
    overallPct: (overall / account.initialCapital) * 100,
  };
}
