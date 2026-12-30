import { fireEvent, render, screen } from "@testing-library/react";
import { expect, it } from "vitest";
import { ProfitStudy, HorizonStudy, PairedExits } from "./Profit";
it("distinguishes missing fills from losses and keeps the regime policy visible", () => {
  const base = {
    name: "Gain",
    window: "Final 200",
    hold: 0,
    days: 200,
    complete: 191,
    active: 191,
    calls: 2000,
    priced: 1990,
    missing: 10,
    skipped: 0,
    hits: 200,
    wins: 900,
    gross: 0.3,
    net: -0.2,
    ci: null,
    daily: null,
    factor: null,
    drawdown: null,
    utilisation: null,
    withoutBest: null,
  };
  render(
    <ProfitStudy
      data={{
        start: "start",
        end: "end",
        split: "split",
        screen: { paired: 0, passed: false, certified: false, tests: { net: false }, lift: null },
        rows: [base, { ...base, name: "Regime policy", hold: -1, net: null }],
        groups: [],
        costs: [],
        controls: [],
        paired: [],
      }}
    />,
  );
  expect(screen.getByText("-0.200%")).toBeTruthy();
  fireEvent.change(screen.getByLabelText("Hold"), { target: { value: "120" } });
  expect(screen.queryByText("-0.200%")).toBeNull();
  expect(screen.getByText("Regime policy")).toBeTruthy();
});

it("labels partial replay returns and separates the frozen period", () => {
  const row = {
    name: "Adaptive",
    calls: 10,
    hits: 1,
    active: 0,
    priced: 9,
    missing: 1,
    net: 0.7,
    daily: null,
    ci: null,
  };
  render(
    <HorizonStudy
      data={{ start: "A", end: "B", rows: [row], walk: [{ ...row, net: -1 }], blocks: ["Missing fills"] }}
    />,
  );
  expect(screen.getByText("0.700% partial")).toBeTruthy();
  fireEvent.change(screen.getByLabelText(/Replay period/), { target: { value: "walk" } });
  expect(screen.getByText("-1.000% partial")).toBeTruthy();
});

it("distinguishes selection bias from exit improvement", () => {
  render(
    <PairedExits
      report={{
        start: "A",
        end: "B",
        matched: 69,
        changed: 0,
        timed: 0.58,
        close: 0.58,
        excluded: 21,
        excludedClose: -2.66,
        missingClose: 0,
        consensusCalls: 0,
        consensusDays: 0,
        consensusMissing: 0,
        consensusNet: null,
      }}
    />,
  );
  expect(screen.getByText(/No priced trade tested/)).toBeTruthy();
  expect(screen.getByText(/No evidence of profitability/)).toBeTruthy();
});
