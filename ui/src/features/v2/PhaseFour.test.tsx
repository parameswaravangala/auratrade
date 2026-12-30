import { fireEvent, render, screen } from "@testing-library/react";
import { expect, it } from "vitest";
import { EarlyPanel } from "./PhaseFour";
it("distinguishes abstention from losses and filters periods and times", () => {
  const row = {
    window: 190,
    minute: 30,
    name: "Selective",
    active: 0,
    calls: 0,
    hits: 0,
    priced: 0,
    declines: 0,
    mean: null,
  };
  render(
    <EarlyPanel
      data={{
        start: "A",
        end: "B",
        tail: "C",
        rows: [row, { ...row, window: 60, minute: 5, name: "Frozen Balanced", mean: -0.25 }],
      }}
    />,
  );
  expect(screen.getAllByText("—")).toHaveLength(3);
  fireEvent.change(screen.getByLabelText(/Minutes after open/), { target: { value: "5" } });
  expect(screen.queryByText("Selective")).toBeNull();
  fireEvent.change(screen.getByLabelText(/Period/), { target: { value: "60" } });
  expect(screen.getByText("-0.250%")).toBeTruthy();
});
