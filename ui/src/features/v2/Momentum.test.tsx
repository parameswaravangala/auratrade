import { expect, it } from "vitest";
import { render, screen } from "@testing-library/react";
import { Momentum } from "./Momentum";
import study from "./momentumStudy.json";

it("keeps all comparisons available while hiding stale calls", () => {
  const at = "2026-12-29T04:15:00Z";
  const value = {
    at,
    status: "Paper calls",
    days: 0,
    blocked: [],
    withdrawals: ["OLD"],
    lists: { close: ["NEW"] },
    rows: [],
  };
  const { rerender } = render(<Momentum value={value} now={Date.parse(at)} expanded />);
  expect(screen.getByText(/Withdrawn from close list/)).toBeTruthy();
  expect(study.days).toBe(250);
  expect(study.rows.map((r) => r.name).sort()).toEqual([
    "Adaptive",
    "Continuation",
    "Exhaustion",
    "Momentum",
    "Primary",
    "Signal",
    "Unguarded",
  ]);
  for (const r of study.rows) {
    expect(r.declines).toBeLessThanOrEqual(r.priced);
    expect(r.priced).toBeLessThanOrEqual(r.calls);
    expect(r.horizons).toHaveLength(5);
  }
  rerender(<Momentum value={value} now={Date.parse(at) + 180000} />);
  expect(screen.queryByText(/Withdrawn from close list/)).toBeNull();
  expect(screen.getByText("Momentum")).toBeTruthy();
});
