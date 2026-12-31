import { render, screen, fireEvent } from "@testing-library/react";
import { it, expect } from "vitest";
import { OrdinaryResults } from "./OrdinaryPanel";
const base = {
  name: "Pooled market context",
  days: 997,
  active: 3,
  trades: 5,
  wins: 2,
  accuracy: 40,
  net: 10,
  buy: 100,
  stress: -1,
  drawdown: 3,
};
const data = {
  start: "a",
  end: "b",
  ordinary: 505,
  idle: 504,
  removed: ["date1", "date2", "date3"],
  added: { Other: [{ day: "newday", net: 17, wins: 1, calls: 1 }] },
  windows: {
    "Fixed exclusions": [base, { ...base, name: "Other", net: 27 }],
    "All sessions": [{ ...base, days: 1000 }],
  },
};
it("shows the fixed dates and incremental profit", () => {
  render(<OrdinaryResults data={data} />);
  expect(screen.getByText(/date1, date2, date3/)).toBeTruthy();
  fireEvent.click(screen.getByRole("button", { name: "Show every experiment" }));
  expect(screen.getByText("₹17")).toBeTruthy();
  fireEvent.change(screen.getByRole("combobox"), { target: { value: "All sessions" } });
  expect(screen.getByText(/1000 dates · No exclusions/)).toBeTruthy();
});
it("requires the reference portfolio", () => {
  render(<OrdinaryResults data={{ ...data, windows: {} }} />);
  expect(screen.getByText("Control unavailable")).toBeTruthy();
});

it("separates the additional and total results", () => {
  const name = "09:25 then 09:35";
  render(
    <OrdinaryResults
      data={{
        ...data,
        added: { [name]: [] },
        windows: { "Fixed exclusions": [base, { ...base, name, net: 17, trades: 7, wins: 4 }] },
      }}
    />,
  );
  expect(screen.getByRole("status").textContent).toContain("2 additional wins in 2 extra fills");
  expect(screen.getByRole("status").textContent).toContain("₹7 added");
});
