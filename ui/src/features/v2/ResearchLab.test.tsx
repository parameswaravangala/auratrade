import { render, screen, fireEvent } from "@testing-library/react";
import { it, expect } from "vitest";
import { ResearchLab } from "./ResearchLab";
const at = "2026-12-28T03:25:00Z",
  now = Date.parse(at);
const value = {
  version: "lab-1",
  at,
  inputs: at,
  day: "2026-12-28",
  prior: "2026-12-24",
  status: "Confirmed",
  regime: "sideways",
  regimeDays: 1,
  sessions: 1,
  weights: { rotation: 0 },
  counts: { rotation: 1 },
  rule: {},
  nextRule: {},
  accumulation: [],
  rotation: [],
  accumulated: 0,
  rotating: 0,
  eventCount: 0,
  sized: 0,
  matches: 0,
  alertCount: 1,
  events: [],
  sectors: [],
  patterns: [],
  news: {},
  alerts: [{ symbol: "EXAMPLE", at, rank: 5, minutes: 3, gain: 0.04, since: 0.02, volume: 0.16 }],
  trials: [{ name: "rotation", active: true, days: 1, hits: 2, better: 1, worse: 0, picks: ["SAMPLE"] }],
  recent: [],
};
it("distinguishes observations and confirmed experiments", () => {
  render(<ResearchLab value={value} now={now + 200000} />);
  expect(screen.getByRole("alert")).toBeTruthy();
  fireEvent.click(screen.getByText(/Intraday alerts/));
  expect(screen.getByText("EXAMPLE")).toBeVisible();
  fireEvent.click(screen.getByText(/Paper rankings and performance/));
  expect(screen.getByText("SAMPLE")).toBeVisible();
});
it("hides unconfirmed and prior day predictions", () => {
  const r = render(<ResearchLab value={{ ...value, status: "Excluded" }} now={now} />);
  expect(screen.queryByText("SAMPLE")).toBeNull();
  r.rerender(<ResearchLab value={value} now={now + 86400000} />);
  expect(screen.queryByText("EXAMPLE")).toBeNull();
});
