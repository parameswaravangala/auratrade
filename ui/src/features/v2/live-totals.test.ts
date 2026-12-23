import { describe, expect, it } from "vitest";
import type { PaperLiveValuation } from "@/api/schemas";
import { todayPct } from "@/features/realtime/realtime-prices";
import { liveTotals } from "./live-totals";

const account = { cash: 400, initialCapital: 1000 };
const valuation = (rows: { currentValue: number | null; dayPnl: number | null }[]) =>
  ({ holdings: rows }) as unknown as PaperLiveValuation;

describe("live totals", () => {
  it("measures today against yesterday's value and overall against the start", () => {
    const t = liveTotals(
      account,
      valuation([
        { currentValue: 500, dayPnl: 20 },
        { currentValue: 200, dayPnl: -20 },
      ]),
    );
    expect(t).toMatchObject({ today: 0, todayPct: 0, overall: 100 });
    expect(t?.overallPct).toBeCloseTo(10);
    expect(liveTotals(account, valuation([{ currentValue: 660, dayPnl: 60 }]))?.todayPct).toBeCloseTo(6);
  });

  it("gives no total when a holding has no price, and zero for an empty account", () => {
    expect(liveTotals(account, valuation([{ currentValue: null, dayPnl: null }]))).toBeNull();
    expect(liveTotals(account, undefined)).toBeNull();
    expect(liveTotals({ cash: 1000, initialCapital: 1000 }, valuation([]))).toMatchObject({
      today: 0,
      overallPct: 0,
    });
  });
});

describe("today's change", () => {
  const p = {
    instrumentId: 1,
    price: 110,
    marketTime: null,
    receivedAt: null,
    barStart: null,
    source: null,
    status: "RECENT_UNVERIFIED" as const,
  };
  it("needs a previous close and is never computed from an old close", () => {
    expect(todayPct({ ...p, previousClose: 100 })).toBeCloseTo(10);
    expect(todayPct(p)).toBeNull();
    expect(todayPct({ ...p, status: "DAILY_CLOSE", previousClose: 100 })).toBeNull();
    expect(todayPct(undefined)).toBeNull();
  });
});
