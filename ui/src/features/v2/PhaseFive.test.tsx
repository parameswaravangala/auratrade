import { fireEvent, render, screen } from "@testing-library/react";
import { expect, it } from "vitest";
import { Study } from "./PhaseFive";

const row = {
  window: 250,
  minute: 30,
  name: "Execution",
  active: 0,
  days: 250,
  calls: 0,
  priced: 0,
  hits: 0,
  added: 0,
  lost: 1,
  declines: 0,
  delayed: 0,
  gross: null,
  net: null,
  delay: null,
};
const data = {
  start: "2025-04-09",
  end: "2026-04-15",
  shared: "2025-07-08",
  cost: 0.2,
  promotion: "Awaiting independent evidence",
  coverage: [],
  rows: [row, { ...row, window: 190, minute: 5, name: "Discovery", calls: 10, hits: 2, net: -0.23 }],
};
it("distinguishes unavailable prices from zero and exposes delay", () => {
  render(<Study data={data} />);
  expect(screen.getAllByText("—")).toHaveLength(3);
  fireEvent.click(screen.getByLabelText("More metrics"));
  expect(screen.getByText("Net +1 min")).toBeTruthy();
});
it("filters both dates and checkpoints", () => {
  render(<Study data={data} />);
  fireEvent.change(screen.getByLabelText("Checkpoint"), { target: { value: "5" } });
  fireEvent.change(screen.getByLabelText("Replay"), { target: { value: "190" } });
  expect(screen.getByText("-0.230%")).toBeTruthy();
  expect(screen.getByText("20.00%")).toBeTruthy();
  expect(screen.queryByText("Execution")).toBeNull();
});
