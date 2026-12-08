import { describe, expect, it } from "vitest";
import { mergePrice, type DisplayPrice } from "./realtime-prices";

const base: DisplayPrice = {
  instrumentId: 1,
  price: 100,
  marketTime: "2026-12-08T04:30:00Z",
  receivedAt: "2026-12-08T04:30:01Z",
  barStart: null,
  source: null,
  status: "RECENT_UNVERIFIED",
};

describe("realtime price reconciliation", () => {
  it("does not overwrite a newer quote with an older snapshot", () => {
    const older: DisplayPrice = {
      ...base,
      price: 90,
      marketTime: "2026-12-08T04:29:00Z",
    };
    expect(mergePrice(base, older)).toBe(base);
  });

  it("retains last available price when a snapshot has no price", () => {
    expect(mergePrice(base, { ...base, price: null, status: "UNAVAILABLE" })).toEqual({
      ...base,
      status: "LAST_AVAILABLE",
    });
  });

  it("accepts a newer observation", () => {
    const newer = { ...base, price: 101, marketTime: "2026-12-08T04:31:00Z" };
    expect(mergePrice(base, newer)).toBe(newer);
  });
});
