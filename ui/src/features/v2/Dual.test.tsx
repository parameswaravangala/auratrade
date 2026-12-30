import { fireEvent, render, screen } from "@testing-library/react";
import { it, expect } from "vitest";
import { Comparison } from "./Dual";
it("keeps earlier rankings at their own cutoff and abstention separate from losses", () => {
  const row = {
    window: "Full",
    minute: 5,
    name: "Leader",
    days: 750,
    active: 750,
    delay: 1,
    calls: 100,
    hits: 9,
    priced: 99,
    net: -0.34,
  };
  render(
    <Comparison
      data={{
        start: "2023",
        end: "2026",
        rows: [
          row,
          { ...row, name: "Primary", minute: 0 },
          { ...row, window: "Latest 250", name: "Approved", calls: 0, priced: 0, hits: 0, net: null },
        ],
      }}
    />,
  );
  expect(screen.getByText("9.00%")).toBeTruthy();
  expect(screen.queryByText("Primary")).toBeNull();
  fireEvent.change(screen.getByRole("combobox"), { target: { value: "0" } });
  expect(screen.getByText("Primary")).toBeTruthy();
  fireEvent.change(screen.getByRole("combobox"), { target: { value: "5" } });
  fireEvent.click(screen.getByRole("checkbox"));
  expect(screen.getAllByText("—")).toHaveLength(2);
});
