import { render, screen } from "@testing-library/react";
import { it, expect } from "vitest";
import { PhasePanel } from "./PhaseThree";

const at = "2026-12-29T04:15:00Z";
const now = Date.parse(at);
const data = {
  days: 0,
  target: 250,
  requested: 100,
  received: 1,
  start: "2025-04-09",
  end: "2026-04-15",
  asOf: at,
  through: "",
  universe: 100,
  expected: 100,
  eligible: 0,
  usable: 0,
  reachable: 0,
  early: 0,
  earlyHits: 0,
  lead: 0,
  original: { Primary: 186 },
  champions: {},
  failures: {},
  missed: {},
  news: 0,
  positioned: 0,
  rows: [],
};

it("separates unscored history from published comparisons", () => {
  const { rerender } = render(<PhasePanel data={data} value={null} expanded now={now} />);
  expect(screen.getByText(/first complete request/)).toBeTruthy();
  expect(screen.queryByRole("table")).toBeNull();
  rerender(
    <PhasePanel
      data={{
        ...data,
        days: 1,
        through: data.start,
        rows: [{ name: "Signal", calls: 10, hits: 2, priced: 9, declines: 3, mean: null }],
      }}
      value={null}
      expanded
      now={now}
    />,
  );
  expect(screen.getByText("20.00%")).toBeTruthy();
  expect(screen.getByText("33.33%")).toBeTruthy();
});
it("hides expired paper calls", () => {
  const value = {
    at,
    model: "Breakout",
    status: "Paper",
    days: 0,
    picks: [{ symbol: "TEST", setup: "Holding", confidence: null, sample: 0, event: "", score: 4 }],
  };
  const { rerender } = render(<PhasePanel data={undefined} value={value} expanded now={now} />);
  expect(screen.getByText("TEST")).toBeTruthy();
  rerender(<PhasePanel data={undefined} value={value} expanded now={now + 120000} />);
  expect(screen.queryByText("TEST")).toBeNull();
});
