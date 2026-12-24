import { screen, within } from "@testing-library/react";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";

// Synthetic symbols only.
const LIST = {
  session: "2018-05-17",
  madeAt: "2018-05-17T03:21:00Z",
  receivedAt: "2018-05-17T03:22:00Z",
  provenInTime: true,
  picks: [
    {
      symbol: "SYN42",
      rank: 42,
      headline: "Synthetic order",
      source: "ET_INDUSTRY",
      reason: "named in the headline",
    },
    { symbol: "SYN01", rank: 1, headline: null, source: null, reason: null },
  ],
};
const FORECAST = {
  session: "2018-05-17",
  status: "PUBLISHED",
  reason: "none",
  receivedAt: "2018-05-17T03:10:00Z",
  provenInTime: true,
  model: "synthetic",
  picks: ["SYN01", "SYN02"],
  outcomeStatus: "PUBLISHED",
  hits: 1,
  ndcg: 0.1,
  top: ["SYN42", "SYN01"],
};
const panel = async (body: object) => {
  server.use(
    http.get("*/api/v1/owner/omega-link/track-b", () =>
      HttpResponse.json({ activation: null, forecasts: [], ...body }),
    ),
  );
  renderApp("/v2/opportunities");
  return within(await screen.findByRole("region", { name: "OMEGA recommendations" }));
};

describe("OMEGA recommendations on the Radar", () => {
  it("shows one list with its reasons and results", async () => {
    const p = await panel({ newsPicks: [LIST], forecasts: [FORECAST] });
    expect(p.getByRole("link", { name: "SYN42" })).toHaveAttribute("href", "/v2/stocks/SYN42");
    expect(p.getByText("Synthetic order")).toBeVisible();
    expect(p.getByText("ET INDUSTRY · named in the headline")).toBeVisible();
    expect(p.getByText(/No notable news/)).toBeVisible();
    expect(p.getByText(/Experiment · not validated · no orders/)).toBeVisible();
    expect(p.getByText(/Fixed by OMEGA at 08:51 IST/)).toBeVisible();
    expect(p.getByText(/over 1 session: these lists 2, the same ranking without news 1/)).toBeVisible();
    expect(p.getAllByText("yes")).toHaveLength(2);
    expect(p.getByText(/This is an earlier list/)).toBeVisible();
    expect(screen.queryByRole("region", { name: "Omega top 10" })).toBeNull();
    expect(p.queryByText(/after 09:00/)).toBeNull();
  });

  it("says when it arrived after 09:00 and claims no result before the close", async () => {
    const p = await panel({
      newsPicks: [{ ...LIST, receivedAt: "2018-05-17T04:10:00Z", provenInTime: false }],
      forecasts: [{ ...FORECAST, outcomeStatus: null, hits: null, ndcg: null, top: [] }],
    });
    expect(p.getByText(/received it at 09:40 IST, after 09:00/)).toBeVisible();
    expect(p.queryByText(/In the day/)).toBeNull();
  });

  it("says so when there is no list", async () => {
    expect((await panel({})).getByText(/No recommendations have been received/)).toBeVisible();
  });
});
