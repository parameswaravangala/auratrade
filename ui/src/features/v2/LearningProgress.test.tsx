import { render, screen, fireEvent } from "@testing-library/react";
import { it, expect } from "vitest";
import { LearningProgress } from "./LearningProgress";
const at = "2026-12-24T13:00:00Z";
const review = {
  day: "2026-12-24",
  eligible: true,
  status: "PUBLISHED",
  coverage: 1,
  exclusion: "",
  hits: 1,
  regime: "calm",
  results: { adaptive: { hits: 2, mean: 0.02, added: ["NEW"], removed: ["OLD"] } },
  details: [
    {
      symbol: "ABC",
      result: "Hit",
      notes: ["Prior surge continued"],
      evidence: {},
      detected: { at, gain: 0.03, rank: 1 },
    },
  ],
};
const value = {
  at,
  version: "eod-1",
  promotion: false,
  plan: "Confirmed",
  sessions: 2,
  scored: 1,
  paired: 1,
  hits: 1,
  warmup: 5,
  window: 60,
  weights: { extended: { days: 1, shift: 0 } },
  comparisons: [{ name: "adaptive", hits: 2, better: 1, worse: 0 }],
  recent: [
    review,
    {
      ...review,
      day: "2026-12-23",
      eligible: false,
      exclusion: "No prospective plan",
      results: {},
      details: [],
    },
  ],
};
it("shows paired outcomes, detection and exclusions", () => {
  render(<LearningProgress value={value} now={Date.parse(at) + 181000} />);
  expect(screen.getByRole("alert")).toBeTruthy();
  expect(screen.getByText(/Prior surge continued/)).toBeTruthy();
  expect(screen.getByText(/18:30:00 · #1/)).toBeTruthy();
  expect(screen.getByText(/NEW \/ OLD/)).toBeTruthy();
  fireEvent.change(screen.getByRole("combobox"), { target: { value: "2026-12-23" } });
  expect(screen.getByText(/No prospective plan/)).toBeTruthy();
  expect(screen.queryByText("ABC")).toBeNull();
});
it("isolates incompatible learning data", () => {
  render(<LearningProgress value={{ ...value, promotion: true }} now={0} />);
  expect(screen.getByText(/learning unavailable/)).toBeTruthy();
});
