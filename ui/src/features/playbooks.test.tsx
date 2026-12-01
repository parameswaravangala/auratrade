import { render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { PORTFOLIO } from "@/test/fixtures";
import { BacktestResult } from "./playbooks/BacktestResult";

// The chart draws on canvas, which jsdom lacks.
vi.mock("@/features/playbooks/EquityChart", () => ({
  EquityChart: ({ days }: { days: unknown[] }) => <div data-testid="equity-chart">{days.length} weeks</div>,
}));

describe("BacktestResult", () => {
  it("renders portfolio performance against the benchmark and its trade diagnostics", () => {
    render(<BacktestResult report={PORTFOLIO} />);

    const headline = screen.getByLabelText("Headline numbers");
    expect(headline).toHaveTextContent("+12.3%");
    expect(headline).toHaveTextContent("Nifty +8.7%");
    expect(headline).toHaveTextContent("−31.4%");
    expect(screen.getByRole("table", { name: "Returns by year" })).toHaveTextContent("2024+30.1%+8.8%yes");
    expect(screen.getByRole("table", { name: "Worst trades" })).toHaveTextContent("Gapped through stop");
    expect(screen.getByText(/Survivorship bias/)).toBeInTheDocument();
    expect(screen.getByTestId("equity-chart")).toHaveTextContent("2 weeks");
  });
});
