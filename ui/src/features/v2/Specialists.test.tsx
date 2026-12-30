import { fireEvent, render, screen } from "@testing-library/react";
import { it, expect } from "vitest";
import { SpecialistStudy } from "./Specialists";
it("does not turn abstention into a profit or include later picks before open", () => {
  const row = {
    minute: 30,
    name: "S7 Selective",
    days: 750,
    calls: 0,
    hits: 0,
    active: 0,
    priced: 0,
    net: 0,
    declines: 0,
    lag: 0,
    delayed: 0,
  };
  render(
    <SpecialistStudy
      data={{
        start: "A",
        end: "B",
        days: 750,
        coverage: {},
        gates: {},
        stress: {
          "30": [{ calls: 1, near: 0, flat: 0, kept: 1, stressed: -0.2, base: 0.6, perDay: 0, stressDay: 0 }],
        },
        rows: [
          row,
          { ...row, name: "Gain" },
          { ...row, name: "S7 Sector" },
          { ...row, name: "Primary", minute: 0 },
        ],
        recent: [],
      }}
    />,
  );
  expect(screen.getByText(/Execution check/)).toHaveTextContent("Failed");
  expect(screen.getByText("0 of 750 days")).toBeInTheDocument();
  expect(screen.queryByText("S7 Sector")).toBeNull();
  fireEvent.click(screen.getByLabelText("All rankings"));
  expect(screen.getByText("S7 Sector")).toBeInTheDocument();
  fireEvent.change(screen.getByRole("combobox"), { target: { value: "0" } });
  expect(screen.queryByText("Gain")).toBeNull();
  expect(screen.getByText("Primary")).toBeInTheDocument();
});
