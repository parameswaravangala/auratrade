import { screen, within } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { renderApp } from "@/test/render";

describe("Screen vs Radar", () => {
  it("shows the screen's picks next to the Radar's top shares, each with its place in the other", async () => {
    renderApp("/v2/opportunities?horizon=swing");

    const picks = await screen.findByRole("table", { name: "Screen picks" });
    expect(within(picks).getByText("ACME").closest("tr")).toHaveTextContent("#2 (95.5)");
    expect(within(picks).getByText("OMEGA").closest("tr")).toHaveTextContent("not ranked");

    const radar = screen.getByRole("table", { name: "Radar top shares" });
    expect(within(radar).getByText("ACME").closest("tr")).toHaveTextContent("#1");
    expect(within(radar).getByText("ZETA").closest("tr")).toHaveTextContent("—");
    expect(screen.getByText(/screen picks are also in the Radar's top 2/)).toBeInTheDocument();
  });
});
