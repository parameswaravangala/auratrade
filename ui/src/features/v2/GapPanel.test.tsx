import { fireEvent, render, screen } from "@testing-library/react";
import { it, expect } from "vitest";
import { GapStudy, GapLive } from "./GapPanel";
const now = Date.parse("2026-12-31T03:48:30Z");
const data = {
  at: "2026-12-31T03:48:00Z",
  first: "2026-12-31",
  day: "2026-12-31",
  status: "Paper",
  stages: [
    {
      time: "09:18",
      state: "Collecting",
      sessions: 0,
      missed: 0,
      last: null,
      plan: {
        at: "2026-12-31T03:48:00Z",
        eligible: 110,
        picks: [{ symbol: "ABC", probability: 0.65, net: 0.2, upside: 0.7, guarded: true, win: 0.6 }],
      },
    },
  ],
};
it("separates continuation, remaining upside and stale forecasts", () => {
  const view = render(<GapLive data={data} now={now} />);
  expect(screen.getByText("Continue")).toBeTruthy();
  expect(screen.getByText("0.70%")).toBeTruthy();
  view.rerender(<GapLive data={data} now={now + 120000} />);
  expect(screen.queryByText("ABC")).toBeNull();
  expect(screen.getByRole("status").textContent).toMatch(/Stale/);
});
it("labels blocked paper picks", () => {
  render(
    <GapLive
      data={{ ...data, stages: [{ ...data.stages[0]!, state: "Rejected: stressed losses" }] }}
      now={now}
    />,
  );
  expect(screen.getByText("Blocked")).toBeTruthy();
});
it("distinguishes frozen evidence from full replay and shows sensitivity", () => {
  const row = {
    name: "09:18 Guarded",
    days: 200,
    active: 9,
    calls: 10,
    priced: 9,
    wins: 4,
    correct: 6,
    tested: 10,
    accuracy: 60,
    baseline: 50,
    remaining: 55,
    net: 1,
    profit: 100,
    stress: 0.8,
    withoutBest: -0.3,
    brier: 0.2,
    complete: 199,
    ci: null,
  };
  render(
    <GapStudy
      data={{
        start: "A",
        split: "B",
        end: "C",
        warmup: 21,
        windows: { Frozen: [row], Full: [{ ...row, days: 1000, net: -1 }] },
      }}
    />,
  );
  expect(screen.getByText("1.000% partial")).toBeTruthy();
  expect(screen.getByText("-0.300%")).toBeTruthy();
  fireEvent.change(screen.getByRole("combobox"), { target: { value: "Full" } });
  expect(screen.getByText("-1.000% partial")).toBeTruthy();
});
