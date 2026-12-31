import { fireEvent, render, screen } from "@testing-library/react";
import { expect, it } from "vitest";
import { RecheckResults } from "./RecheckPanel";
const base = {
  name: "Prior",
  wins: 2,
  trades: 3,
  active: 3,
  accuracy: 66.67,
  days: 997,
  net: 100,
  drawdown: 4,
  stress: 89,
  buy: 5500,
};
const empty = {
  ...base,
  name: "09:40",
  coverage: 997,
  idle: 100,
  extraDays: 0,
  change: 0,
  incrementStress: 0,
  extra: [],
};
const added = {
  ...empty,
  name: "Sequential checks",
  wins: 3,
  trades: 4,
  net: 135,
  change: 35,
  incrementStress: 33,
  extraDays: 1,
  extra: [{ day: "2026-02-11", time: "10:00", symbol: "EXAMPLE", prob: 0.6, buy: 1000, net: 35 }],
};
const data = {
  start: "a",
  end: "b",
  removed: ["one", "two", "three"],
  windows: {
    "Same three excluded": { base, models: [added, empty] },
    "All sessions": { base: { ...base, days: 1000 }, models: [empty] },
  },
};
it("shows incremental wins separately from total and clears stale selections", () => {
  render(<RecheckResults data={data} />);
  expect(screen.getByText(/one, two, three/)).toBeTruthy();
  expect(screen.getByRole("status").textContent).toContain("1 / 1 extra trades profitable");
  expect(screen.getByText("EXAMPLE")).toBeTruthy();
  fireEvent.change(screen.getByLabelText(/Rule/), { target: { value: "1" } });
  expect(screen.queryByText("EXAMPLE")).toBeNull();
  fireEvent.change(screen.getByLabelText(/Period/), { target: { value: "All sessions" } });
  expect(screen.getByText(/1000 dates in view · No exclusions/)).toBeTruthy();
});
it("does not display a missing matched period as zero profit", () => {
  render(<RecheckResults data={{ ...data, windows: {} }} />);
  expect(screen.getByText("Matched comparison unavailable")).toBeTruthy();
});
