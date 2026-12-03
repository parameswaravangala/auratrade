import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { http, HttpResponse } from "msw";
import { describe, expect, it, vi } from "vitest";
import type { Watchlist, WatchlistRow } from "@/api/schemas";
import { PAPER_ACCOUNT } from "@/test/fixtures";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";
import { WatchlistToggle } from "./WatchlistToggle";

vi.mock("./EquityVsNiftyChart", () => ({ EquityVsNiftyChart: () => <div /> }));

// Synthetic symbols and values only (CLAUDE.md: fixtures are synthetic).
const ROW: WatchlistRow = {
  instrumentId: 42,
  symbol: "NOVA",
  name: "NOVA LTD",
  addedAt: "2026-12-01T12:00:00Z",
  addedBy: "OWNER",
  addedFrom: "RADAR",
  note: "watch results",
  addedSession: "2026-12-01",
  addedClose: 100,
  scoreAtAdd: 72.5,
  tagsAtAdd: ["pullback-continuation"],
  lastSession: "2026-12-02",
  lastClose: 108,
  dayChangePct: 2.5,
  sinceAddedPct: 8,
  radar: { session: "2026-12-02", score: 74, tags: [], rank: 12, onRadar: true },
  live: { price: 110.16, freshness: "LIVE", at: "2026-12-03T05:00:00Z" },
  liveChangePct: 2,
};

const list = (items: WatchlistRow[]): Watchlist => ({
  accountId: 1,
  accountName: "rs-paper",
  source: "UPSTOX",
  session: "2026-12-02",
  count: items.length,
  maxItems: 200,
  asOf: "2026-12-03T05:00:00Z",
  items,
});

function renderToggle() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={qc}>
      <WatchlistToggle symbol="NOVA" from="RADAR" />
    </QueryClientProvider>,
  );
}

describe("Watchlist (V2)", () => {
  it("adds a share to the only account's watchlist and shows it as listed", async () => {
    let items: WatchlistRow[] = [];
    let posted: unknown;
    server.use(
      http.get("*/api/v1/paper/accounts/:id/watchlist", () => HttpResponse.json(list(items))),
      http.post("*/api/v1/paper/accounts/:id/watchlist/items", async ({ request }) => {
        posted = await request.json();
        items = [ROW];
        return HttpResponse.json(ROW, { status: 201 });
      }),
    );
    renderToggle();

    // The first button is a disabled placeholder while accounts load; wait for the live one.
    await waitFor(() => {
      expect(screen.getByRole("button", { name: /Add to watchlist/ })).toBeEnabled();
    });
    await userEvent.click(screen.getByRole("button", { name: /Add to watchlist/ }));

    expect(await screen.findByRole("button", { name: /On watchlist/ })).toHaveAttribute(
      "aria-pressed",
      "true",
    );
    expect(posted).toEqual({ symbol: "NOVA", from: "RADAR", note: null });
  });

  it("offers one checkbox per account when there are several", async () => {
    server.use(
      http.get("*/api/v1/paper/accounts", () =>
        HttpResponse.json([PAPER_ACCOUNT, { ...PAPER_ACCOUNT, id: 2, name: "auto-swing-1" }]),
      ),
      http.get("*/api/v1/paper/accounts/:id/watchlist", ({ params }) =>
        HttpResponse.json(params.id === "2" ? { ...list([ROW]), accountId: 2 } : list([])),
      ),
    );
    renderToggle();

    await userEvent.click(await screen.findByRole("button", { name: /Watchlists/ }));
    const menu = screen.getByRole("group", { name: "Watchlists for NOVA" });
    expect(await within(menu).findByRole("checkbox", { name: /auto-swing-1/ })).toBeChecked();
    expect(within(menu).getByRole("checkbox", { name: new RegExp(PAPER_ACCOUNT.name) })).not.toBeChecked();
  });

  it("shows a server refusal instead of pretending it worked", async () => {
    server.use(
      http.get("*/api/v1/paper/accounts/:id/watchlist", () => HttpResponse.json(list([]))),
      http.post("*/api/v1/paper/accounts/:id/watchlist/items", () =>
        HttpResponse.json(
          { title: "Conflict", status: 409, detail: "the watchlist holds at most 200 shares" },
          { status: 409 },
        ),
      ),
    );
    renderToggle();

    // The first button is a disabled placeholder while accounts load; wait for the live one.
    await waitFor(() => {
      expect(screen.getByRole("button", { name: /Add to watchlist/ })).toBeEnabled();
    });
    await userEvent.click(screen.getByRole("button", { name: /Add to watchlist/ }));

    expect(await screen.findByRole("alert")).toHaveTextContent("at most 200 shares");
  });

  it("lists the account's watchlist on Paper Trading and removes a share", async () => {
    let items: WatchlistRow[] = [ROW];
    server.use(
      http.get("*/api/v1/paper/accounts/:id/watchlist", () => HttpResponse.json(list(items))),
      http.delete("*/api/v1/paper/accounts/:id/watchlist/items/:instrumentId", () => {
        items = [];
        return new HttpResponse(null, { status: 204 });
      }),
    );
    renderApp("/v2/paper");

    await userEvent.click(await screen.findByRole("tab", { name: "Watchlist" }));
    const table = await screen.findByRole("table", { name: "Watchlist" });
    const row = within(table).getByRole("row", { name: /NOVA/ });
    expect(within(row).getByText("+8.00%")).toBeInTheDocument();
    expect(within(row).getByText("74 · #12")).toBeInTheDocument();
    expect(within(row).getByText(/you · radar/)).toBeInTheDocument();

    await userEvent.click(within(row).getByRole("button", { name: "Remove NOVA from the watchlist" }));

    expect(await screen.findByText(/Nothing on rs-paper's watchlist yet/)).toBeInTheDocument();
  });
});
