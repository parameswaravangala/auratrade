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

  describe("with several accounts", () => {
    const TWO = [PAPER_ACCOUNT, { ...PAPER_ACCOUNT, id: 2, name: "auto-swing-1" }];
    const box = (name: RegExp) =>
      within(screen.getByRole("group", { name: "Watchlists for NOVA" })).getByRole("checkbox", { name });

    it("shows on the closed button how many watchlists hold the share", async () => {
      server.use(
        http.get("*/api/v1/paper/accounts", () => HttpResponse.json(TWO)),
        http.get("*/api/v1/paper/accounts/:id/watchlist", ({ params }) =>
          HttpResponse.json(params.id === "2" ? { ...list([ROW]), accountId: 2 } : list([])),
        ),
      );
      renderToggle();

      expect(await screen.findByRole("button", { name: /On 1 of 2 watchlists/ })).toBeInTheDocument();
    });

    // The owner's report: "I can't see the check box checked even though I have clicked it".
    it("is not left unchecked after a click: ticks at once and stays ticked once saved", async () => {
      let items: WatchlistRow[] = [];
      let release: () => void = () => undefined;
      const answered = new Promise<void>((r) => (release = r));
      server.use(
        http.get("*/api/v1/paper/accounts", () => HttpResponse.json(TWO)),
        http.get("*/api/v1/paper/accounts/:id/watchlist", ({ params }) =>
          HttpResponse.json(params.id === "1" ? list(items) : { ...list([]), accountId: 2 }),
        ),
        http.post("*/api/v1/paper/accounts/:id/watchlist/items", async () => {
          await answered;
          items = [ROW];
          return HttpResponse.json(ROW, { status: 201 });
        }),
      );
      renderToggle();
      await userEvent.click(await screen.findByRole("button", { name: /Watchlists/ }));
      const mine = new RegExp(PAPER_ACCOUNT.name);
      await waitFor(() => {
        expect(box(mine)).toBeEnabled();
      });

      await userEvent.click(box(mine));
      expect(box(mine)).toBeChecked(); // while the request runs, not reverted to empty
      release();
      await waitFor(() => {
        expect(box(mine)).toBeEnabled();
      });
      expect(box(mine)).toBeChecked();
      expect(box(/auto-swing-1/)).not.toBeChecked();
    });

    it("rolls the box back and says why when saving fails", async () => {
      let release: () => void = () => undefined;
      const answered = new Promise<void>((r) => (release = r));
      server.use(
        http.get("*/api/v1/paper/accounts", () => HttpResponse.json(TWO)),
        http.get("*/api/v1/paper/accounts/:id/watchlist", ({ params }) =>
          HttpResponse.json(params.id === "1" ? list([]) : { ...list([]), accountId: 2 }),
        ),
        http.post("*/api/v1/paper/accounts/:id/watchlist/items", async () => {
          await answered;
          return HttpResponse.json(
            { title: "Internal Server Error", status: 500, detail: "database unavailable" },
            { status: 500 },
          );
        }),
      );
      renderToggle();
      await userEvent.click(await screen.findByRole("button", { name: /Watchlists/ }));
      const mine = new RegExp(PAPER_ACCOUNT.name);
      await waitFor(() => {
        expect(box(mine)).toBeEnabled();
      });

      await userEvent.click(box(mine));
      expect(box(mine)).toBeChecked();
      release();

      expect(await screen.findByRole("alert")).toHaveTextContent("database unavailable");
      await waitFor(() => {
        expect(box(mine)).not.toBeChecked();
      });
      expect(box(mine)).toBeEnabled();
    });

    it("re-reads the watchlist after a refusal so the box shows the server's state", async () => {
      // Another tab (or the automatic watchlist) listed the share after this page loaded it.
      let items: WatchlistRow[] = [];
      server.use(
        http.get("*/api/v1/paper/accounts", () => HttpResponse.json(TWO)),
        http.get("*/api/v1/paper/accounts/:id/watchlist", ({ params }) =>
          HttpResponse.json(params.id === "1" ? list(items) : { ...list([]), accountId: 2 }),
        ),
        http.post("*/api/v1/paper/accounts/:id/watchlist/items", () => {
          items = [ROW];
          return HttpResponse.json(
            { title: "Conflict", status: 409, detail: "NOVA is already on this watchlist" },
            { status: 409 },
          );
        }),
      );
      renderToggle();
      await userEvent.click(await screen.findByRole("button", { name: /Watchlists/ }));
      const mine = new RegExp(PAPER_ACCOUNT.name);
      await waitFor(() => {
        expect(box(mine)).toBeEnabled();
      });

      await userEvent.click(box(mine));

      expect(await screen.findByRole("alert")).toHaveTextContent("already on this watchlist");
      await waitFor(() => {
        expect(box(mine)).toBeChecked();
      });
    });

    it("does not show an empty box while the watchlist is still loading", async () => {
      server.use(
        http.get("*/api/v1/paper/accounts", () => HttpResponse.json(TWO)),
        http.get("*/api/v1/paper/accounts/:id/watchlist", () => new Promise<never>(() => undefined)),
      );
      renderToggle();
      await userEvent.click(await screen.findByRole("button", { name: /Watchlists/ }));

      const loading = box(new RegExp(PAPER_ACCOUNT.name)) as HTMLInputElement;
      expect(loading).toBeDisabled();
      expect(loading.indeterminate).toBe(true);
    });

    it("closes the menu when the page switches to another share", async () => {
      server.use(
        http.get("*/api/v1/paper/accounts", () => HttpResponse.json(TWO)),
        http.get("*/api/v1/paper/accounts/:id/watchlist", () => HttpResponse.json(list([]))),
      );
      const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
      const view = (symbol: string) => (
        <QueryClientProvider client={qc}>
          <WatchlistToggle symbol={symbol} from="RADAR" />
        </QueryClientProvider>
      );
      const { rerender } = render(view("NOVA"));
      await userEvent.click(await screen.findByRole("button", { name: /Watchlists/ }));
      expect(screen.getByRole("group", { name: "Watchlists for NOVA" })).toBeInTheDocument();

      rerender(view("ORBIT"));

      expect(screen.queryByRole("group")).not.toBeInTheDocument();
    });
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
