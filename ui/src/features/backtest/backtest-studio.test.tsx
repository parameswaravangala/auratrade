import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it } from "vitest";
import { renderApp } from "@/test/render";

describe("Backtest Studio", () => {
  it("renders the dedicated batch configuration and strategy list", async () => {
    renderApp("/playbooks");
    expect(await screen.findByRole("heading", { name: "Backtest Studio" })).toBeInTheDocument();
    expect(await screen.findByText("relative-strength-leaders")).toBeInTheDocument();
    expect(screen.getByText("Simulation protocol")).toBeInTheDocument();
  });

  it("allows selecting multiple strategies and opens the comparison workspace", async () => {
    const user = userEvent.setup();
    renderApp("/playbooks");
    await user.click(await screen.findByRole("button", { name: /relative-strength-leaders/ }));
    await user.click(screen.getByRole("button", { name: /pullback-to-50dma/ }));
    expect(screen.getByText("Selected")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Comparison & results" }));
    expect(screen.getByRole("heading", { name: "Batch comparison" })).toBeInTheDocument();
  });
});

describe("Strategy Creation Studio", () => {
  it("has its own route and editable rule builder", async () => {
    const user = userEvent.setup();
    renderApp("/strategy-create");
    expect(await screen.findByRole("heading", { name: "Strategy Creation Studio" })).toBeInTheDocument();
    expect(screen.getByLabelText("Strategy name")).toBeInTheDocument();
    await user.click(screen.getAllByRole("button", { name: "Add condition" })[0]);
    expect(screen.getAllByText("RSI(14)").length).toBeGreaterThan(0);
    await user.click(screen.getByRole("button", { name: "Save local draft" }));
    expect(screen.getByText(/not been persisted to the server/i)).toBeInTheDocument();
  });
});
