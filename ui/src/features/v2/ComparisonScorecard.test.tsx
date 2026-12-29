import { expect, it } from "vitest";
import { render, screen, fireEvent } from "@testing-library/react";
import { ComparisonScorecard } from "./ComparisonScorecard";
const day = "2026-12-28",
  at = day + "T04:00:00Z",
  now = Date.parse(at);
const top = "ABCDEFGHIJ".split("");
const names = top.slice(0, 9).concat("X");
const rank = { names, at: day + "T03:01:00Z" };
const current = {
  day,
  phase: "Live",
  at,
  through: at,
  valid: 100,
  expected: 102,
  excluded: 1,
  scans: 7,
  top,
  gains: { A: 0.1, J: 0.15 },
  alerts: { A: { at: day + "T03:50:00Z", gain: 0.05 } },
  first: { A: { at: day + "T03:55:00Z", rank: 1, gain: 0.08 } },
  reasons: { news: "Learning news effects" },
  ranks: {
    primary: rank,
    continuation: rank,
    exhaustion: rank,
    adaptive: rank,
    catalyst: { names: top, at: day + "T03:22:00Z" },
  },
};
const value = {
  version: "scorecard-1",
  current,
  history: [{ ...current, day: "2026-12-24", phase: "Final" }],
};
it("shows incremental hits, observation times and a daily close", () => {
  render(<ComparisonScorecard value={value} now={now} />);
  expect(screen.getByText(/Live · provisional/)).toBeVisible();
  expect(screen.getByText(/Learning news effects/)).toBeTruthy();
  expect(screen.getByRole("button", { name: "Catalyst size vs Primary" })).toHaveTextContent("10 vs 9");
  expect(screen.getByText(/Unique against all four · J/)).toBeTruthy();
  fireEvent.click(screen.getByRole("button", { name: "Intraday alerts vs Adaptive" }));
  expect(screen.getByText("49.0 min later")).toBeTruthy();
  expect(screen.getByText("5.0 min earlier")).toBeTruthy();
  fireEvent.change(screen.getByRole("combobox", { name: "Session" }), {
    target: { value: "2026-12-24" },
  });
  expect(screen.getByText("EOD analysis")).toBeVisible();
});
it("renders all 32 comparisons when available and hides stale data on rollover", () => {
  const ranks = Object.fromEntries(
    [
      "primary",
      "continuation",
      "exhaustion",
      "adaptive",
      "catalyst",
      "accumulation",
      "rotation",
      "news",
      "patterns",
      "regime",
      "hypothesis",
    ].map((k) => [k, rank]),
  );
  const r = render(
    <ComparisonScorecard value={{ ...value, current: { ...current, ranks, reasons: {} } }} now={now} />,
  );
  expect(screen.getAllByRole("button")).toHaveLength(32);
  r.rerender(<ComparisonScorecard value={value} now={now + 86400000} />);
  expect(screen.queryByRole("button")).toBeNull();
});
it("does not score thin coverage", () => {
  render(
    <ComparisonScorecard
      value={{ ...value, current: { ...current, top: [], phase: "Insufficient quote coverage" } }}
      now={now + 190000}
    />,
  );
  expect(screen.getByRole("alert")).toBeTruthy();
  expect(screen.queryByRole("button")).toBeNull();
});

it("distinguishes replay from delivered alerts and exposes missed leaders", () => {
  const quality = { baseline: {}, replay: true, watch: current.alerts, priority: {} };
  render(<ComparisonScorecard now={now} value={{ ...value, current: { ...current, quality } }} />);
  fireEvent.click(screen.getByText(/Signal quality/));
  expect(screen.getByText(/Scan replay/)).toBeVisible();
  expect(screen.getByText(/Original leaders without confirmation · A/)).toBeVisible();
  expect(screen.getByText(/Confirmed · 0 leaders in 0 signals/)).toBeVisible();
});

it("compares forward closes without counting replays", () => {
  const quality = {
    baseline: { primary: rank.names },
    replay: false,
    watch: current.alerts,
    priority: current.alerts,
  };
  const final = { ...current, phase: "Final", quality };
  render(
    <ComparisonScorecard
      now={now}
      value={{
        ...value,
        current: final,
        history: [{ ...final, day: "2026-12-24", quality: { ...quality, replay: true } }],
      }}
    />,
  );
  fireEvent.click(screen.getByText(/Signal quality/));
  expect(screen.getByText(/Across 1 completed paper sessions/)).toBeVisible();
});

it("shows a confirmed fifth list, cutoff misses, and factor progress only on its own date", () => {
  const signalRank = {
    day,
    updated: at,
    status: "Frozen",
    cards: {
      [day]: {
        signal: { at: day + "T04:15:05Z", scan: day + "T04:14:33Z", names: ["J", "C"] },
        means: { signal: [0.012, 2] },
        leaders: { A: { swapped: [], primary: 1, why: "Below score cutoff", volume: [at, 0.024] } },
        learning: { at, warmup: 5, factors: { rotation: [0, 1, 5, 0.01] } },
      },
    },
  };
  render(
    <ComparisonScorecard
      value={{ ...value, current: { ...current, phase: "Final", at: day + "T12:00:00Z" } }}
      now={now + 36000000}
      signalRank={signalRank}
    />,
  );
  expect(screen.getAllByText("2/2")[0]).toBeVisible();
  expect(screen.getByText(/Only in the 09:45 list · J/)).toBeVisible();
  fireEvent.click(screen.getByText(/Detection times and missed/));
  fireEvent.click(screen.getByText(/^A · 10.00%/));
  expect(screen.getByText(/Below score cutoff/)).toBeVisible();
  fireEvent.click(screen.getByText(/Daily learning/));
  expect(screen.getByText(/rank shift 0 → 1/)).toBeVisible();
  fireEvent.change(screen.getByLabelText("Session"), { target: { value: "2026-12-24" } });
  expect(screen.queryByText("2/2")).toBeNull();
});
it("does not score provisional signal picks", () => {
  render(
    <ComparisonScorecard
      value={value}
      now={now}
      signalRank={{ day, updated: at, status: "Provisional", rows: [{ symbol: "J" }], cards: {} }}
    />,
  );
  expect(screen.getByText("Pending")).toBeVisible();
  expect(screen.queryByText(/Only in the 09:45 list/)).toBeNull();
});
