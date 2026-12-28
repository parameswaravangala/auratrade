import { screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it } from "vitest";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";
import { seenNews, warnedNews } from "./news-memory";

// Synthetic symbols only.
const minutes = (n: number) => new Date(Date.now() - n * 60_000 - 5_000).toISOString();
const share = {
  symbol: "SYN01",
  reason: "named in the headline",
  held: false,
  listed: false,
  effect: "good",
  grave: false,
  action: "WATCH",
  advice: "Good news, but not one of OMEGA's picks.",
};
const story = {
  id: "a",
  headline: "Synthetic order won",
  link: "https://news.example/a",
  at: minutes(2),
  receivedAt: minutes(1),
  shownAt: null as string | null,
  sources: "ET_INDUSTRY",
  world: false,
  publishers: 0,
  shares: [share],
};
const world = {
  ...story,
  id: "b",
  headline: "Synthetic truce extended",
  link: null,
  at: minutes(70),
  sources: "BBC_WORLD, OILPRICE",
  world: true,
  publishers: 7,
  shares: [],
};
const use = (stories: object[], receivedAt: string | null = minutes(1)) => {
  server.use(
    http.get("*/api/v1/owner/omega-link/live-news", () =>
      HttpResponse.json({ asOf: minutes(0), receivedAt, stories }),
    ),
  );
};

beforeEach(() => {
  localStorage.clear();
  seenNews.forget();
  warnedNews.forget();
});

describe("Live news", () => {
  it("shows the feed on the Radar and filters it", async () => {
    use([
      {
        ...story,
        shares: [
          { ...share, held: true, action: "HOLD", advice: "Good news, but there is not enough free cash." },
        ],
      },
      world,
    ]);
    renderApp("/v2/opportunities?horizon=news");
    const p = within(await screen.findByRole("region", { name: "Live news" }));
    expect(await p.findByRole("link", { name: "Synthetic order won" })).toHaveAttribute(
      "rel",
      "noopener noreferrer",
    );
    expect(p.getByText("2 min ago")).toBeVisible();
    expect(p.getByText("1 hour ago")).toBeVisible();
    expect(p.getAllByText(/^Published .* · Received .* IST$/)).toHaveLength(2);
    expect(p.getAllByText("New")).toHaveLength(2);
    expect(p.getByText("You hold it")).toBeVisible();
    expect(p.getByText("▲ Positive")).toBeVisible();
    expect(p.getByText("Hold")).toBeVisible();
    expect(p.getByText(/not enough free cash/)).toBeVisible();
    expect(p.getByText(/7 publishers/)).toBeVisible();
    expect(p.getByText(/can be wrong/)).toBeVisible();
    await userEvent.click(p.getByRole("button", { name: "World" }));
    expect(p.queryByText("Synthetic order won")).toBeNull();
    expect(p.getByText("Synthetic truce extended")).toBeVisible();
    await userEvent.click(p.getByRole("button", { name: "News on my shares" }));
    expect(p.getByText("Synthetic order won")).toBeVisible();
    await userEvent.click(p.getByRole("button", { name: "News on OMEGA's picks" }));
    expect(p.getByText(/on OMEGA's picks\./)).toBeVisible();
    expect(screen.queryByRole("region", { name: "Breaking news" })).toBeNull();
  });

  it("counts what is unread on other screens and opens it at the side", async () => {
    seenNews.add(["b"]);
    use([story, world]);
    renderApp("/v2/decision-desk");
    await userEvent.click(await screen.findByRole("button", { name: "Live news, 1 unread" }));
    const p = within(screen.getByRole("region", { name: "Live news side view" }));
    expect(await p.findByText("Synthetic order won")).toBeVisible();
    expect(p.getAllByText("New")).toHaveLength(1);
    await waitFor(() => {
      expect(screen.getByRole("button", { name: "Live news" })).toBeVisible();
    });
    await userEvent.keyboard("{Escape}");
    expect(screen.queryByRole("region", { name: "Live news side view" })).toBeNull();
  });

  it("warns once, and only about recent news that matters to a held or listed share", async () => {
    const bad = { ...share, effect: "bad" };
    use([
      { ...story, id: "1", headline: "Held and bad", shares: [{ ...bad, held: true }] },
      { ...story, id: "2", headline: "Listed and serious", shares: [{ ...bad, grave: true, listed: true }] },
      { ...story, id: "3", headline: "Listed and bad", shares: [{ ...bad, listed: true }] },
      { ...story, id: "4", headline: "Serious elsewhere", shares: [{ ...bad, grave: true }] },
      { ...story, id: "5", headline: "Held but old", at: minutes(150), shares: [{ ...bad, held: true }] },
    ]);
    renderApp("/v2/decision-desk");
    expect(await screen.findByText("SYN01: Held and bad")).toBeInTheDocument();
    expect(await screen.findByText("SYN01: Listed and serious")).toBeInTheDocument();
    expect(screen.queryByText(/Listed and bad|Serious elsewhere|Held but old/)).toBeNull();
    expect([...warnedNews.read()].sort()).toEqual(["1", "2", "5"]);
  });

  it("does not suggest buying without a live price", async () => {
    use([
      {
        ...story,
        shares: [{ ...share, listed: true, action: "BUY", advice: "Good news, and one of OMEGA's picks." }],
      },
    ]);
    renderApp("/v2/opportunities?horizon=news");
    const p = within(await screen.findByRole("region", { name: "Live news" }));
    expect(await p.findByText("Wait")).toBeVisible();
    expect(p.getByText(/no live price to check/)).toBeVisible();
    expect(p.queryByText("Consider buying")).toBeNull();
  });

  it("reports what is on the screen for the first time and shows that time", async () => {
    const sent: unknown[] = [];
    server.use(
      http.post("*/api/v1/owner/omega-link/live-news/shown", async ({ request }) => {
        sent.push(await request.json());
        return HttpResponse.json({ added: 1 });
      }),
    );
    use([story, { ...world, shownAt: minutes(60) }]);
    renderApp("/v2/opportunities?horizon=news");
    const p = within(await screen.findByRole("region", { name: "Live news" }));
    expect(await p.findByText(/· Displayed .* IST$/)).toBeVisible();
    await waitFor(() => {
      expect(sent).toEqual([{ ids: ["a"] }]);
    });
  });

  it("says so when nothing has been received", async () => {
    use([], null);
    renderApp("/v2/opportunities?horizon=news");
    const p = within(await screen.findByRole("region", { name: "Live news" }));
    expect(await p.findByText("No news has been received from OMEGA yet.")).toBeVisible();
  });
});
