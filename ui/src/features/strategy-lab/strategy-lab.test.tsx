import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it } from "vitest";
import { renderApp } from "@/test/render";

describe("Strategy Intelligence Lab", () => {
  it("shows the strategy constellation and DNA workspace", async () => {
    renderApp("/strategy-lab");
    expect(await screen.findByRole("heading", { name: "Strategy Intelligence Lab" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /Momentum Breakout/ })).toBeInTheDocument();
    expect(screen.getByText("Strategy DNA")).toBeInTheDocument();
  });

  it("switches strategy and exposes evolution hypothesis controls", async () => {
    const user = userEvent.setup();
    renderApp("/strategy-lab");
    await user.click(await screen.findByRole("button", { name: /Relative Strength/ }));
    expect(screen.getByRole("heading", { name: "Relative Strength" })).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Evolution studio" }));
    expect(screen.getByText(/Add sector-relative strength/)).toBeInTheDocument();
    expect(screen.getByLabelText("Variant hypothesis")).toBeInTheDocument();
  });

  it("runs strategy validation only when requested", async () => {
    const user = userEvent.setup();
    renderApp("/strategy-lab");
    const validation = await screen.findByRole("button", { name: "Validation & approval" });
    await user.click(validation);
    const panel = screen.getByRole("region", { name: /Selected intelligence/ });
    expect(within(panel).getByRole("button", { name: "Run validation" })).toBeEnabled();
    expect(within(panel).getByText(/No validation run loaded/)).toBeInTheDocument();
  });
  
  it("renders the validation stage ribbon before a run starts", async () => {
    const user = userEvent.setup();
    renderApp("/strategy-lab");
    await user.click(await screen.findByRole("button", { name: "Validation & approval" }));
    expect(screen.getByRole("navigation", { name: "Strategy validation stages" })).toBeInTheDocument();
    expect(screen.getByLabelText("Request: pending")).toBeInTheDocument();
    expect(screen.getByLabelText("Historical replay: pending")).toBeInTheDocument();
    expect(screen.getByLabelText("Validation report: pending")).toBeInTheDocument();
  });
});
