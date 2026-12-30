import { render, screen, fireEvent } from "@testing-library/react";
import { expect, it } from "vitest";
import { DiscoveryStudy } from "./Discovery";
it("separates gross, costs and missing returns and limits recent data to pre-open", () => {
  const row = {
    name: "Blend",
    minute: 5,
    window: "Full",
    hits: 4,
    calls: 10,
    priced: 10,
    gross: 2.5,
    days: 1,
    active: 1,
    wins: 6,
    netCI: null,
    hitCI: null,
    complete: 1,
  };
  render(
    <DiscoveryStudy
      data={{
        start: "a",
        end: "b",
        last: "c",
        frozen: "d",
        through: "e",
        events: 1,
        recent: 176,
        approved: [],
        review: {},
        rows: [
          row,
          { ...row, name: "Selective", priced: 0, calls: 0, gross: 0 },
          { ...row, name: "Daily only", minute: 0, window: "Recent open" },
        ],
      }}
    />,
  );
  expect(screen.getByText("-0.250%")).toBeTruthy();
  expect(screen.getByText("0.250%")).toBeTruthy();
  fireEvent.change(screen.getByLabelText(/Round-trip/), { target: { value: "20" } });
  expect(screen.getByText("0.050%")).toBeTruthy();
  fireEvent.change(screen.getByLabelText(/Evaluation/), { target: { value: "Recent open" } });
  expect(screen.getByText("Daily only")).toBeTruthy();
  expect(screen.queryByText("09:20")).toBeNull();
});
