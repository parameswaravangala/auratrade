import { render, screen, fireEvent } from "@testing-library/react";
import { it, expect } from "vitest";
import { MorningBrief } from "./MorningBrief";
const at = "2026-12-28T03:22:00Z",
  now = Date.parse(at);
const six = {
  day: "2026-12-28",
  prior: "2026-12-24",
  asof: "2026-12-28T00:30:00Z",
  raw: 25,
  stories: 10,
  positive: 1,
  negative: 0,
  conflicts: 0,
  examples: [],
  headlines: [],
  actions: [],
  sources: [],
  warnings: [],
  headwinds: [],
  world: {},
  fii: null,
  dii: null,
};
const value = {
  at,
  plan: "Confirmed",
  brief: { created: at, six, latest: { ...six, asof: at, stories: 14 }, checks: {} },
  officialAt: at,
  paperAt: at,
  board: Object.fromEntries(
    ["primary", "continuation", "exhaustion", "adaptive"].map((k) => [
      k,
      Array.from({ length: 10 }, (_, i) => ({ symbol: k + String(i), reason: k + " evidence " + String(i) })),
    ]),
  ),
};
it("separates later arrivals and shows all 40 ranking reasons", () => {
  render(<MorningBrief value={value} now={now} />);
  expect(screen.getByText(/4 additional stories/)).toBeTruthy();
  expect(screen.getAllByRole("cell")).toHaveLength(40);
  fireEvent.click(screen.getByText("adaptive9"));
  expect(screen.getByText("adaptive evidence 9")).toBeVisible();
});
it("never presents yesterday's picks as today's", () => {
  render(<MorningBrief value={value} now={now + 86400000} />);
  expect(screen.queryByText("adaptive9")).toBeNull();
});
