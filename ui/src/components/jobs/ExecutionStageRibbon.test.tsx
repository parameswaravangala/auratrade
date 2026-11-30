import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { ExecutionStageRibbon } from "./ExecutionStageRibbon";

describe("ExecutionStageRibbon", () => {
  it("shows completed, active and pending stages accessibly", () => {
    render(
      <ExecutionStageRibbon
        stages={[
          { id: "prepare", label: "Prepare data", status: "completed" },
          {
            id: "replay",
            label: "Historical replay",
            status: "running",
            detail: "Evaluating configuration 3",
          },
          { id: "report", label: "Build report", status: "pending" },
        ]}
      />,
    );

    expect(screen.getByRole("navigation", { name: "Execution stages" })).toBeInTheDocument();
    expect(screen.getByLabelText("Prepare data: completed")).toBeInTheDocument();
    expect(screen.getByLabelText("Historical replay: running")).toHaveAttribute("aria-current", "step");
    expect(screen.getByText("Evaluating configuration 3")).toBeInTheDocument();
    expect(screen.getByLabelText("Build report: pending")).toBeInTheDocument();
  });

  it("shows a failed stage without marking later stages complete", () => {
    render(
      <ExecutionStageRibbon
        stages={[
          { id: "replay", label: "Historical replay", status: "failed", detail: "Data unavailable" },
          { id: "report", label: "Build report", status: "skipped" },
        ]}
      />,
    );

    expect(screen.getByLabelText("Historical replay: failed")).toBeInTheDocument();
    expect(screen.getByLabelText("Build report: skipped")).toBeInTheDocument();
  });
});
