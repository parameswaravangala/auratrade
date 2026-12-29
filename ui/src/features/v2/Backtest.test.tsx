import { it, expect } from "vitest";
import { render, screen, fireEvent } from "@testing-library/react";
import { Backtest } from "./Backtest";
it("shows 60 paired sessions and can isolate a rebuilt date", () => {
  render(<Backtest />);
  expect(screen.getAllByText("7/600")[0]).toBeVisible();
  expect(screen.getAllByText("33/600")[0]).toBeVisible();
  fireEvent.click(screen.getByRole("checkbox"));
  expect(screen.getAllByText(/590$/)[0]).toBeTruthy();
  fireEvent.change(screen.getByLabelText("Period"), { target: { value: "2026-12-23" } });
  expect(screen.queryByRole("checkbox")).toBeNull();
  fireEvent.change(screen.getByLabelText("Inputs"), { target: { value: "sector" } });
  expect(screen.getByText(/Current sector map added/)).toBeVisible();
});

it("compares the hybrid against its unfiltered control in separate windows", () => {
  render(<Backtest />);
  expect(screen.getByText(/Hybrid 23 · Continuation 33 hits/)).toBeVisible();
  fireEvent.change(screen.getByLabelText("Window"), { target: { value: "older" } });
  expect(screen.getByLabelText("Inputs")).toBeDisabled();
  expect(screen.getByText(/16 Apr/)).toBeVisible();
  expect(screen.queryByRole("checkbox")).toBeNull();
});

it("keeps the reversal study separate with cost control and model details", () => {
  render(<Backtest />);
  fireEvent.click(screen.getByRole("button", { name: "250-session validation" }));
  expect(screen.getByText(/250-session validation/)).toBeVisible();
  fireEvent.click(screen.getByRole("button", { name: "Competition" }));
  expect(screen.getByText(/Uses Continuation unless/)).toBeVisible();
  const text = screen.getByRole("table").textContent;
  fireEvent.change(screen.getByLabelText("Round-trip cost"), { target: { value: "50" } });
  expect(screen.getByRole("table").textContent).not.toBe(text);
  fireEvent.click(screen.getByRole("button", { name: /Back to 60/ }));
  expect(screen.getByLabelText("Window")).toBeVisible();
});

it("compares four controls and leaves missing depth unscored", () => {
  render(<Backtest />);
  fireEvent.click(screen.getByRole("button", { name: /Phase 2/ }));
  expect(screen.getByText(/180 hits from/)).toBeVisible();
  expect(screen.getAllByRole("row")).toHaveLength(5);
  fireEvent.change(screen.getByLabelText("Compare"), { target: { value: "Positions" } });
  expect(screen.getByText(/182 hits from/)).toBeVisible();
  fireEvent.change(screen.getByLabelText("Compare"), { target: { value: "Auction" } });
  expect(screen.queryByRole("table")).toBeNull();
  expect(screen.getByText(/Auction unscored/)).toBeVisible();
});

it("distinguishes one and two session deal lags", () => {
  render(<Backtest />);
  fireEvent.click(screen.getByRole("button", { name: /Phase 2/ }));
  fireEvent.click(screen.getByText(/Stock-specific deals/));
  expect(screen.getByText(/Primary · 186 → 186 hits/)).toBeVisible();
  fireEvent.change(screen.getByLabelText("Deal timing"), { target: { value: "2" } });
  expect(screen.getByText(/Primary · 186 → 184 hits/)).toBeVisible();
});

it("separates full-market alerts, eligible volume and filings", () => {
  render(<Backtest />);
  fireEvent.click(screen.getByRole("button", { name: /Phase 4/ }));
  expect(screen.getByText(/5 closing leaders from 266/)).toBeVisible();
  expect(screen.getByText("INDTONER")).toBeVisible();
  fireEvent.change(screen.getByLabelText("Signal study"), { target: { value: "6" } });
  expect(screen.queryByText("INDTONER")).toBeNull();
  expect(screen.getByText(/4 closing leaders from 251/)).toBeVisible();
  fireEvent.change(screen.getByLabelText("Signal study"), { target: { value: "0" } });
  expect(screen.getByText(/12 closing leaders from 304/)).toBeVisible();
});
