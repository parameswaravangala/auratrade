import { it, expect } from "vitest";
import { render, screen, fireEvent } from "@testing-library/react";
import { EarlySignals } from "./EarlySignals";
it("keeps detections separate from forecasts and distinguishes unscored results", () => {
  const updated = "2026-12-28T03:47:00Z";
  render(
    <EarlySignals
      now={Date.parse(updated)}
      value={{
        day: "2026-12-28",
        updated,
        auction: "Captured",
        scans: 3,
        status: [],
        groups: [
          {
            kind: "Volume",
            count: 1,
            hits: null,
            items: [{ symbol: "AAA", at: updated, reason: "Volume acceleration", gain: 3, multiple: 2.1 }],
          },
        ],
      }}
    />,
  );
  fireEvent.click(screen.getByText(/Early observations/));
  expect(screen.getByText(/Separate from forecasts/)).toBeVisible();
  fireEvent.click(screen.getByText(/Unscored/));
  expect(screen.getByText(/3.00% already gained/)).toBeVisible();
});
