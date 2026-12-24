import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";

// Synthetic symbols only.
const REVIEW = {
  session: "2018-05-17",
  madeAt: "2018-05-17T13:00:00Z",
  receivedAt: "2018-05-17T13:01:00Z",
  using: "plain",
  result: -0.0115,
  market: 0.0012,
  picks: [
    {
      symbol: "SYN42",
      change: -0.08,
      headline: "Synthetic order",
      why: "it had already jumped the session before",
    },
    { symbol: "SYN43", change: 0.021, headline: null, why: null },
  ],
  missed: [{ symbol: "SYN50", change: 0.15, headline: null, why: "its news came during the session" }],
  sessions: 2,
  nextLook: 40,
  tried: [
    { rule: "plain", result: -0.0115, lead: null },
    { rule: "no_jumpers+fresh_only", result: 0.001, lead: 0.0125 },
    { rule: "company_only", result: null, lead: null },
  ],
  change: null,
};
const panel = async (reviews?: object[]) => {
  server.use(
    http.get("*/api/v1/owner/omega-link/track-b", () =>
      HttpResponse.json({ activation: null, forecasts: [], ...(reviews && { reviews }) }),
    ),
  );
  renderApp("/v2/omega");
  return within(await screen.findByRole("region", { name: "OMEGA's review" }));
};

describe("OMEGA's review on Omega Research", () => {
  it("says so when there is no review yet, also from an older server", async () => {
    const p = await panel();
    expect(await p.findByText(/No review yet.*0 of 40 sessions/)).toBeVisible();
    expect(p.queryByRole("table")).toBeNull();
  });

  it("shows the result beside the market, the reasons, the misses and the progress", async () => {
    const p = await panel([REVIEW]);
    const days = within(await p.findByRole("table", { name: "Result of each day" }));
    expect(days.getByText("−1.15%")).toBeVisible();
    expect(days.getByText("+0.12%")).toBeVisible();
    expect(days.getByText("1 of 2")).toBeVisible();
    const lost = within(p.getByRole("table", { name: "Picks that fell" }));
    expect(lost.getByRole("link", { name: "SYN42" })).toHaveAttribute("href", "/v2/stocks/SYN42");
    expect(lost.getByText(/it had already jumped/)).toBeVisible();
    expect(lost.queryByText("SYN43")).toBeNull();
    expect(p.getByText("Picks that did not fall: SYN43 +2.10%.")).toBeVisible();
    const missed = within(p.getByRole("table", { name: "Big gainers missed" }));
    expect(missed.getByText("its news came during the session")).toBeVisible();
    expect(p.getByText("2 of 40 sessions")).toBeVisible();
    expect(p.getByText(/not changed anything by itself yet/)).toBeVisible();
    const tests = within(p.getByRole("table", { name: "Changes being tested" }));
    expect(tests.getByText(/8% or more the day before; and count only news that came after/)).toBeVisible();
    expect(tests.getByText("+1.25%")).toBeVisible();
    expect(tests.getByText("not counted yet")).toBeVisible();
    expect(p.getByText(/It places no orders/)).toBeVisible();
  });

  it("opens an earlier day and names the last change OMEGA made", async () => {
    const newest = {
      ...REVIEW,
      session: "2018-05-18",
      picks: [{ symbol: "SYN60", change: 0, headline: null, why: null }],
      missed: [],
      sessions: 40,
      nextLook: 60,
      change: { day: "2018-05-18", rule: "no_jumpers", why: "better by 1.00% a session" },
    };
    const p = await panel([newest, REVIEW]);
    expect(await p.findByText("No pick fell.")).toBeVisible();
    expect(p.getByText(/None of the ten biggest gainers was missed/)).toBeVisible();
    expect(
      p.getByText(/Last change, on .*leave out shares.*Reason: better by 1.00% a session/),
    ).toBeVisible();
    await userEvent.setup().click(p.getByRole("button", { name: /17 May/ }));
    expect(p.getByRole("link", { name: "SYN42" })).toBeVisible();
    expect(p.getByText("40 of 60 sessions")).toBeVisible(); // progress is always the newest
  });
});
