import { render, screen, fireEvent } from "@testing-library/react";
import { expect, it } from "vitest";
import { Comparison, Forward } from "./GuardPanel";
it("separates own exclusions and shared dates", () => {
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
