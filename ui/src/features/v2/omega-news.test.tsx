import { screen, within } from "@testing-library/react";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";

// Synthetic symbols only.
const NEWS = {
  session: "2018-05-17",
  madeAt: "2018-05-17T06:00:00Z",
  frozenAt: "2018-05-17T03:01:00Z",
  stories: 212,
  items: [
    {
      headline: "Synthetic plan for buses",
      link: "https://news.example/a",
      at: "2018-05-17T01:00:00Z",
      tone: "unclear",
      sources: "DDINDIA, HINDU_DELHI",
      shares: [
        { symbol: "SYN01", reason: "about electric buses", move: 0.0123 },
        { symbol: "SYN02", reason: "named in the headline", move: null },
      ],
    },
    {
      headline: "A story without a link",
      link: null,
      at: "2018-05-17T02:00:00Z",
      tone: "good",
      sources: "NSE",
      shares: [{ symbol: "SYN03", reason: "its own filing", move: null }],
    },
  ],
};
const panel = async (news?: object | null) => {
  server.use(
    http.get("*/api/v1/owner/omega-link/track-b", () =>
      HttpResponse.json({ activation: null, forecasts: [], ...(news === undefined ? {} : { news }) }),
    ),
  );
  renderApp("/v2/opportunities");
  return within(await screen.findByRole("region", { name: "News to watch" }));
};

describe("Omega news to watch on the Radar", () => {
  it("lists each story with its source, its shares and why they are linked", async () => {
    const p = await panel(NEWS);
    const story = p.getByRole("link", { name: "Synthetic plan for buses" });
    expect(story).toHaveAttribute("href", "https://news.example/a");
    expect(story).toHaveAttribute("rel", "noopener noreferrer");
    expect(p.getByRole("link", { name: "SYN02" })).toHaveAttribute("href", "/v2/stocks/SYN02");
    expect(p.getByText("about electric buses")).toBeVisible();
    expect(p.getByText(/DDINDIA, HINDU DELHI/)).toBeVisible();
    expect(p.queryByRole("link", { name: "A story without a link" })).toBeNull();
    expect(p.getByText(/not a recommendation/)).toBeVisible();
    expect(p.getByText(/fixed at 08:31 IST/)).toBeVisible();
    expect(p.getByText("This is an earlier list.")).toBeVisible();
  });

  it("says so when there is no list, no linked story or no fixed list", async () => {
    expect((await panel()).getByText(/No news list has been received/)).toBeVisible();
  });

  it("does not claim a check for a list that was not fixed in time", async () => {
    const p = await panel({ ...NEWS, frozenAt: null, items: [] });
    expect(p.getByText(/this session is not checked/)).toBeVisible();
    expect(p.getByText(/No story was linked/)).toBeVisible();
  });
});
