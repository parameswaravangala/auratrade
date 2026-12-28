import { it, expect } from "vitest";
import { render, screen, fireEvent } from "@testing-library/react";
import { PredictionIntelligence } from "./PredictionIntelligence";
const at = "2026-12-28T03:25:00Z";
const data = {
  day: at.slice(0, 10),
  updated: at,
  asof: at,
  depth: 0,
  covered: 5,
  eligible: 6,
  mapped: 3,
  ranked: 5,
  stories: 1,
  lists: { Ensemble: ["AAA"], Catalyst: ["BBB"] },
  warnings: [],
  varying: ["risk"],
  weights: {},
  coefficients: {},
  notes: { BBB: "Contract reported" },
  missing: { CCC: "SHORT_HISTORY" },
  history: [],
};
it("separates replay from paper selections and explains exclusions", () => {
  render(<PredictionIntelligence value={data} comparison={null} now={Date.parse(at)} />);
  expect(screen.getByText(/Replay only/)).toBeVisible();
  const input = screen.getByRole("searchbox");
  fireEvent.change(input, { target: { value: "bbb" } });
  fireEvent.click(screen.getByText("BBB"));
  expect(screen.getByText("Contract reported")).toBeVisible();
  expect(screen.getByText("Catalyst #1")).toBeVisible();
  fireEvent.change(input, { target: { value: "CCC" } });
  fireEvent.click(screen.getByText("CCC"));
  expect(screen.getByText("SHORT_HISTORY")).toBeVisible();
});
it("labels stale forecasts", () => {
  render(<PredictionIntelligence value={{ ...data, at }} comparison={null} now={Date.parse(at) + 400000} />);
  expect(screen.getByRole("alert")).toBeVisible();
  expect(screen.getByText(/Paper forecast/)).toBeVisible();
});
