import { expect, it } from "vitest";
import { render, screen } from "@testing-library/react";
import { PredictionProgress } from "./PredictionProgress";
const day = "2026-12-29",
  updated = day + "T04:16:00Z";
const progress = {
  day,
  updated,
  phase: "Live",
  asOf: updated,
  auction: { attempts: 16, expected: 1611, received: 0, counts: {} },
  lines: {
    Catalyst: { names: ["ABC"], hits: ["ABC"], at: updated },
    "09:20": { names: [], status: "No timely receipt" },
  },
};
it("separates confirmed hits from missed receipts and delayed results", () => {
  const now = Date.parse(updated);
  const { rerender } = render(<PredictionProgress value={{ day, progress }} now={now} />);
  expect(screen.getByText(/1 of 1 matched/)).toBeTruthy();
  expect(screen.getByText(/No timely receipt/)).toBeTruthy();
  expect(screen.getByRole("status").textContent).toContain("16 attempts");
  rerender(<PredictionProgress value={{ day, progress }} now={now + 185000} />);
  expect(screen.queryByText(/1 of 1 matched/)).toBeNull();
  rerender(<PredictionProgress value={{ day: "wrong", progress }} now={now} />);
  expect(screen.getByText(/unavailable/)).toBeTruthy();
});
