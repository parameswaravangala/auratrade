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
  renderApp("/v2/opportunities?horizon=news");
  return within(await screen.findByRole("region", { name: "OMEGA recommendations" }));
};

describe("OMEGA recommendations on the Radar", () => {
  it("shows one list with its reasons and no statistics", async () => {
    const p = await panel({ newsPicks: [LIST], forecasts: [FORECAST] });
    expect(p.getByRole("link", { name: "SYN42" })).toHaveAttribute("href", "/v2/stocks/SYN42");
    expect(p.getByText("Synthetic order")).toBeVisible();
    expect(p.getByText("ET INDUSTRY · named in the headline")).toBeVisible();
    expect(p.getByText(/No notable news/)).toBeVisible();
    expect(p.getByText(/Experiment · not validated · no orders/)).toBeVisible();
    expect(p.getByText(/Made by OMEGA at 08:51 IST/)).toBeVisible();
    expect(p.queryByText(/top 10|session:/)).toBeNull(); // results are for OMEGA to learn from
    expect(p.getByText(/This is an earlier list/)).toBeVisible();
    expect(screen.queryByRole("region", { name: "Omega top 10" })).toBeNull();
    expect(p.queryByText(/after 09:00/)).toBeNull();
  });

  it("shows the newest version during the session, with when and how late a share was added", async () => {
    const first = { ...LIST.picks[1], addedAt: LIST.madeAt, morning: true, movedBefore: null };
    const late = { ...LIST.picks[0], symbol: "SYN77", addedAt: "2018-05-17T05:00:00Z", morning: false };
    const p = await panel({
      newsPicks: [LIST],
      liveList: {
        session: LIST.session,
        madeAt: "2018-05-17T05:00:00Z",
        receivedAt: "2018-05-17T05:00:20Z",
        picks: [
          { ...late, movedBefore: 0.0525 },
          { ...late, symbol: "SYN78", movedBefore: -0.01 },
          { ...late, symbol: "SYN79", movedBefore: null },
          first,
        ],
        dropped: [{ symbol: "SYN42", reason: "bad news: Synthetic order cancelled" }],
        left: [{ symbol: "SYN42", reason: "it fell sharply: 5.1% down" }],
      },
    });
    expect(p.getByText("10:30 IST · already up 5.3%")).toBeVisible();
    expect(p.getByText("10:30 IST · already down 1.0%")).toBeVisible();
    expect(p.getByText("10:30 IST · earlier move not known")).toBeVisible();
    expect(p.getByText("This morning")).toBeVisible();
    expect(p.getByText(/Last changed at 10:30 IST/)).toBeVisible();
    expect(p.getByText(/Left the list: SYN42 \(bad news: Synthetic order cancelled\)/)).toBeVisible();
    const now = within(p.getByRole("table", { name: "OMEGA recommendations list" }));
    expect(now.queryByRole("link", { name: "SYN42" })).toBeNull();

    expect(p.getByRole("heading", { name: "Morning list, as made at 08:51 IST" })).toBeVisible();
    const kept = within(p.getByRole("table", { name: "OMEGA morning list" }));
    expect(kept.getAllByRole("link").map((l) => l.textContent)).toEqual(["SYN42", "SYN01"]);
    expect(kept.getByText("Removed: it fell sharply: 5.1% down")).toBeVisible();
    expect(kept.getByText("Still recommended")).toBeVisible();
    expect(kept.queryByRole("link", { name: "SYN77" })).toBeNull();
  });

  it("does not show an old session's changes on a new morning list", async () => {
    const p = await panel({
      newsPicks: [LIST],
      liveList: {
        session: "2018-05-16",
        madeAt: "2018-05-16T05:00:00Z",
        receivedAt: "2018-05-16T05:00:20Z",
        picks: [],
        dropped: [],
      },
    });
    expect(p.getByRole("link", { name: "SYN42" })).toBeVisible();
    expect(p.queryByText(/Last changed/)).toBeNull();
    expect(p.queryByRole("table", { name: "OMEGA morning list" })).toBeNull(); // one list is enough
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
