import { fireEvent, render, screen } from "@testing-library/react";
import { expect, it } from "vitest";
import { Comparison } from "./PhaseSix";
it("separates pre-open lists and never treats missing prices as zero", () => {
  const row = {
    name: "Gain",
    days: 750,
    minute: 30,
    hits: 0,
    calls: 10,
    priced: 0,
    declines: 0,
    total: 0,
    net: 0,
  };
  render(
    <Comparison
      data={{
        days: 750,
        start: "A",
        end: "B",
        rows: [row, { ...row, minute: 0, name: "Primary" }],
        recent: [{ ...row, name: "Latest", days: 250 }],
        paths: [],
        coverage: [1, 1, 1],
        gates: {},
      }}
    />,
  );
  expect(screen.getByText("Gain")).toBeInTheDocument();
  expect(screen.queryByText("0.00%")).toBeNull();
  fireEvent.click(screen.getByRole("checkbox"));
  expect(screen.getByText("Latest")).toBeInTheDocument();
  fireEvent.click(screen.getByRole("checkbox"));
  fireEvent.change(screen.getByRole("combobox"), { target: { value: "0" } });
  expect(screen.queryByText("Gain")).toBeNull();
  expect(screen.getByText("Primary")).toBeInTheDocument();
});
