import { render, screen, fireEvent } from "@testing-library/react";
import { expect, it } from "vitest";
import { Comparison, Forward, Opportunities } from "./GuardPanel";

const row = {
  name: "Sized + exit",
  days: 997,
  active: 2,
  calls: 2,
  trades: 2,
  wins: 1,
  accuracy: 50,
  positive: 50,
  net: -1,
  roi: -0.5,
  stress: -3,
  drawdown: 3,
  median: null,
  medianDay: null,
  factor: null,
  predicted: null,
  brier: null,
  weekly: null,
  monthly: null,
  failed: ["Sample"],
  blocks: [-1],
  removed: ["day1"],
};
it("reports incremental rather than combined winners", () => {
  const candidate = { ...row, name: "Specialist", wins: 3, trades: 5, net: 76 };
  render(
    <Opportunities
      data={{
        start: "a",
        end: "b",
        candidates: 100,
        common: [],
        sizedDates: ["shared"],
        windows: {
          "All sessions": [row, candidate],
          "Own best 3 excluded": [row, { ...candidate, net: -41 }],
        },
      }}
    />,
  );
  expect(screen.getByText("2 / 3")).toBeTruthy();
  expect(screen.getByText("₹77")).toBeTruthy();
  expect(screen.getByRole("status").textContent).toMatch(/No expansion certified/);
});
it("separates own exclusions and shared dates", () => {
  render(
    <Comparison
      data={{
        start: "a",
        end: "b",
        candidates: 10,
        common: ["shared"],
        windows: { "Own best 3 excluded": [row], "Guarded best 3 excluded": [{ ...row, net: 123 }] },
      }}
    />,
  );
  expect(screen.getByText("₹-1")).toBeTruthy();
  fireEvent.change(screen.getByRole("combobox"), { target: { value: "Guarded best 3 excluded" } });
  expect(screen.getByText(/shared/)).toBeTruthy();
  expect(screen.getByText("₹123")).toBeTruthy();
});
it("hides stale decisions", () => {
  render(
    <Forward
      now={200000}
      data={{
        at: new Date(0).toISOString(),
        status: "paper",
        first: "a",
        eligible: 1,
        picks: [{ symbol: "XYZ", prob: 0.5, cash: 2000, loss: 0.4, rev: 0.3, down: 1, adverse: 2 }],
        last: null,
      }}
    />,
  );
  expect(screen.queryByText(/XYZ/)).toBeNull();
  expect(screen.getByRole("status")).toBeTruthy();
});

it("compares the same removed sessions for both portfolios", () => {
  const focus = { ...row, name: "Pooled market context", trades: 4, wins: 2, net: 91 };
  render(
    <Opportunities
      data={{
        start: "a",
        end: "b",
        candidates: 100,
        common: [],
        sizedDates: ["other"],
        additionalDays: [
          { day: "day1", net: 100, calls: 1, wins: 1 },
          { day: "day2", net: -8, calls: 1, wins: 0 },
        ],
        windows: { "All sessions": [row, focus], "Own best 3 excluded": [row, { ...focus, net: 2 }] },
      }}
    />,
  );
  const summary = screen.getByText(/Same dates/).textContent;
  expect(summary).toContain("₹10 for Sized");
  expect(summary).toContain("remaining · 0");
  expect(summary).toContain("₹-8");
});
