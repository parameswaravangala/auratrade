import { fireEvent, render, screen } from "@testing-library/react";
import { it, expect } from "vitest";
import { Backtest } from "./Backtest";
import { SignalRank } from "./SignalRank";

it("keeps matched controls separate from original lists and minute scans", () => {
  render(<Backtest />);
  fireEvent.click(screen.getByRole("button", { name: "Signal ranking" }));
  expect(screen.getByText("8/570")).toBeVisible();
  expect(screen.getByText("20/570")).toBeVisible();
  fireEvent.change(screen.getByLabelText("Controls"), { target: { value: "original" } });
  expect(screen.getByText("31/570")).toBeVisible();
  fireEvent.change(screen.getByLabelText("Replay"), { target: { value: "one" } });
  expect(screen.getByText("2/10")).toBeVisible();
  expect(screen.queryByLabelText("Controls")).toBeNull();
});
it("explains the source, score, timeliness and close of a paper pick", () => {
  const updated = "2026-12-29T04:15:05Z";
  const item = {
    symbol: "EXAMPLE",
    first: updated,
    score: 43,
    move: 3,
    gain: 4,
    turnover: 1e7,
    sector: "",
    breadth: null,
    event: "Contract",
    multiple: 3,
    parts: { acceleration: 5, liquidity: 7, strength: 10, room: 5, sector: 8, catalyst: 8 },
  };
  render(
    <SignalRank
      now={Date.parse(updated) + 240000}
      value={{
        day: "2026-12-29",
        updated,
        status: "Frozen",
        receipt: updated,
        rows: [item],
        review: { hits: ["EXAMPLE"], remaining: 0.01, priced: 1 },
      }}
    />,
  );
  fireEvent.click(screen.getByText(/signal ranking · Frozen/));
  expect(screen.getByRole("alert")).toBeVisible();
  fireEvent.click(screen.getByText(/1. EXAMPLE/));
  expect(screen.getByText(/filing 8/)).toBeVisible();
  expect(screen.getByText(/1\/1 leaders/)).toBeVisible();
});
