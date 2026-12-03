import { screen, within } from "@testing-library/react";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import type { BackfillStatus } from "@/api/schemas";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";

// Synthetic values only (CLAUDE.md: fixtures are synthetic).
const BACKFILLS: BackfillStatus[] = [
  {
    id: 2,
    source: "FAKE",
    interval: "MINUTE_1",
    from: "2026-01-01",
    to: "2026-01-31",
    series: "EQ",
    status: "PENDING",
    pending: 3,
    done: 0,
    failed: 0,
    candlesStored: 0,
    firstFailures: [],
  },
  {
    id: 1,
    source: "FAKE",
    interval: "MINUTE_1",
    from: "2026-02-01",
    to: "2026-02-02",
    series: "EQ",
    status: "DONE_WITH_FAILURES",
    pending: 0,
    done: 2,
    failed: 1,
    candlesStored: 1500,
    firstFailures: ["SHARE9: validation: OHLC_INCONSISTENT"],
  },
];

describe("Data Health backfill panel", () => {
  it("shows progress of an open 1-minute backfill", async () => {
    server.use(http.get("*/dev/marketdata/backfills", () => HttpResponse.json(BACKFILLS)));
    renderApp("/v2/dashboard");

    const panel = await screen.findByLabelText("MINUTE_1 backfill");
    expect(within(panel).getByText(/1-minute bars · 2026-01-01 to 2026-02-02/)).toBeInTheDocument();
    expect(within(panel).getByRole("progressbar")).toHaveAttribute("aria-valuenow", "50");
    expect(within(panel).getByText(/Requests 1 of 2 finished/)).toHaveTextContent(
      "Items 2 done, 1 failed, 3 pending · 1,500 bars stored",
    );
    expect(within(panel).getByText(/Working on #2/)).toBeInTheDocument();
    expect(within(panel).getByText("SHARE9: validation: OHLC_INCONSISTENT")).toBeInTheDocument();
  });

  it("says so when no backfill is running", async () => {
    server.use(http.get("*/dev/marketdata/backfills", () => HttpResponse.json([])));
    renderApp("/v2/dashboard");
    expect(await screen.findByText("No backfill is running.")).toBeInTheDocument();
  });
});
