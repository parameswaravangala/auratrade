import { fireEvent, render, screen } from "@testing-library/react";
import { describe, it, expect, vi } from "vitest";
import { snapshot } from "./market-radar-schema";
import { MarketRadar } from "./MarketRadar";
const info = vi.hoisted(() => ({ role: "OWNER", at: "2026-12-24T04:00:00Z" }));
vi.mock("@/api/queries", () => ({ useMe: () => ({ data: { role: info.role } }) }));
vi.mock("@/features/paper/account", () => ({ useNow: () => new Date("2026-12-24T04:01:00Z") }));
vi.mock("@tanstack/react-query", () => ({
  useQuery: () => ({
    data: {
      at: info.at,
      rows: [{ symbol: "SYNTH", price: 20, change: 5, gap: 2, since_open: 3, volume_ratio: null }],
      forecast: "MISSED",
      valid: 1,
      expected: 2,
      alerts: ["Partial coverage"],
      state: "Partial",
      review: [],
    },
  }),
}));
describe("market radar", () => {
  it("shows observed gainers without a forecast", () => {
    render(<MarketRadar />);
    expect(screen.getByText("SYNTH")).toBeInTheDocument();
    expect(screen.getByRole("alert")).toHaveTextContent("Partial coverage");
  });
  it("can change and collapse the visible workspace without losing the search", () => {
    render(<MarketRadar />);
    const search = screen.getByRole("textbox");
    fireEvent.change(search, { target: { value: "SYN" } });
    fireEvent.click(screen.getByRole("button", { name: "Rankings" }));
    expect(screen.queryByText("SYNTH")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Movers" }));
    expect(screen.getByRole("textbox")).toHaveValue("SYN");
    fireEvent.click(screen.getByRole("button", { name: /Omega/ }));
    expect(screen.queryByRole("textbox")).toBeNull();
    expect(screen.getByRole("alert")).toHaveTextContent("Partial coverage");
  });
  it("does not show stale quotes", () => {
    info.at = "2026-12-24T03:55:00Z";
    render(<MarketRadar />);
    expect(screen.queryByText("SYNTH")).not.toBeInTheDocument();
    expect(screen.getByRole("alert")).toHaveTextContent("overdue");
  });
  it("is not shown to non-owners", () => {
    info.role = "VIEWER";
    render(<MarketRadar />);
    expect(screen.queryByText("Market radar")).not.toBeInTheDocument();
  });
  it("rejects malformed response data", () => {
    expect(snapshot.safeParse({ rows: [] }).success).toBe(false);
  });
});
