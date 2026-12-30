import { render, screen, fireEvent } from "@testing-library/react";
import { it, expect } from "vitest";
import { ExecutionStudy } from "./Execution";
it("separates cost, unavailable fills and incomplete delayed history", () => {
  const row = {
    window: "Full",
    name: "Gain",
    minute: 5,
    delay: 1,
    days: 750,
    active: 1,
    calls: 10,
    priced: 1,
    hits: 1,
    pricedHits: 0,
    gross: 1,
    declines: 0,
    exits: 0,
  };
  render(
    <ExecutionStudy
      data={{
        days: 750,
        start: "A",
        end: "B",
        passed: false,
        history: 60,
        rows: [row, { ...row, name: "Validated", calls: 0, priced: 0, active: 0 }],
        attr: [],
      }}
    />,
  );
  expect(screen.getByText("0.50%")).toBeInTheDocument();
  expect(screen.getAllByText("—").length).toBeGreaterThan(0);
  fireEvent.change(screen.getByLabelText("Cost"), { target: { value: "20" } });
  expect(screen.getByText("0.80%")).toBeInTheDocument();
  fireEvent.change(screen.getByLabelText("Decision"), { target: { value: "30" } });
  fireEvent.change(screen.getByLabelText("Delay"), { target: { value: "3" } });
  expect(screen.getByRole("alert")).toHaveTextContent("too small");
});
