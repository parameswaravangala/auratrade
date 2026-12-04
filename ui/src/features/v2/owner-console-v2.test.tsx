import { screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import type { AutonomyEvent, OwnerAccountRow, OwnerConsole } from "@/api/schemas";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";

// Synthetic accounts and values only (CLAUDE.md: fixtures are synthetic).
const row = (over: Partial<OwnerAccountRow>): OwnerAccountRow => ({
  id: 1,
  name: "rs-paper",
  screen: "relative-strength-leaders",
  active: true,
  status: "ACTIVE",
  startedOn: "2026-11-26",
  initialCapital: 1_000_000,
  cash: 400_000,
  equity: 1_020_000,
  equitySession: "2026-12-02",
  returnPct: 2,
  positions: 6,
  maxPositions: 10,
  proposed: 2,
  approvedWaiting: 0,
  watchlist: 3,
  autonomySwitch: false,
  autonomous: false,
  holderUserId: null,
  holderUsername: null,
  clonedFrom: null,
  ...over,
});

function backend(masterOn: boolean, events: AutonomyEvent[] = []) {
  const posts: { url: string; body: unknown }[] = [];
  let master = masterOn;
  let autoSwitch = true;
  const console_ = (): OwnerConsole => ({
    master: { enabled: master, changedAt: "2026-12-03T10:00:00Z", changedBy: "owner", note: null },
    shadowAccounts: [],
    accounts: [
      row({}),
      row({
        id: 2,
        name: "auto-swing",
        returnPct: -1.5,
        autonomySwitch: autoSwitch,
        autonomous: autoSwitch && master,
      }),
    ],
  });
  server.use(
    http.get("/api/v1/owner/accounts", () => HttpResponse.json(console_())),
    http.get("/api/v1/owner/autonomy/events", () => HttpResponse.json(events)),
    http.post("/api/v1/owner/autonomy", async ({ request }) => {
      const body = (await request.json()) as { enabled: boolean };
      posts.push({ url: "master", body });
      master = body.enabled;
      return HttpResponse.json(console_().master);
    }),
    http.post("/api/v1/owner/accounts/:id/autonomy", async ({ request, params }) => {
      const body = (await request.json()) as { enabled: boolean };
      posts.push({ url: `account ${String(params.id)}`, body });
      autoSwitch = body.enabled;
      return HttpResponse.json(console_().master);
    }),
  );
  return posts;
}

describe("Owner console", () => {
  it("lists every account with its mode and says the master switch is off", async () => {
    backend(false);
    renderApp("/v2/accounts");

    const table = await screen.findByRole("table", { name: "Paper accounts" });
    const [, manual, auto] = within(table).getAllByRole("row");
    expect(within(table).getAllByRole("row")).toHaveLength(3);
    expect(within(manual as HTMLElement).getByText("Approval")).toBeInTheDocument();
    expect(within(auto as HTMLElement).getByText("On, master off")).toBeInTheDocument();
    expect(screen.getByText(/Autonomous paper trading: OFF/)).toBeInTheDocument();
    expect(screen.getByText("No changes yet. Everything starts off.")).toBeInTheDocument();
  });

  it("turns the master switch on with a note, and an account switch off", async () => {
    const posts = backend(false, [
      {
        id: 1,
        accountId: 2,
        enabled: true,
        changedAt: "2026-12-03T09:00:00Z",
        changedBy: "owner",
        note: "trial",
      },
    ]);
    renderApp("/v2/accounts");
    const user = userEvent.setup();

    const log = await screen.findByRole("region", { name: "Switch changes" });
    expect(await within(log).findByText(/auto-swing turned/)).toHaveTextContent("trial");
    await user.type(await screen.findByPlaceholderText("why, for the change log"), "watch a few days");
    await user.click(screen.getByRole("switch", { name: "Master autonomy switch" }));

    await waitFor(() => {
      expect(posts).toContainEqual({ url: "master", body: { enabled: true, note: "watch a few days" } });
    });
    await screen.findByText(/Autonomous paper trading: ON/);
    expect(await screen.findByText("Autonomous")).toBeInTheDocument();

    await user.click(screen.getByRole("switch", { name: "Autonomy for auto-swing" }));
    await waitFor(() => {
      expect(posts).toContainEqual({ url: "account 2", body: { enabled: false, note: null } });
    });
  });

  it("resets an account only with a reason and a second click, and says what was archived", async () => {
    backend(false);
    const resets: unknown[] = [];
    server.use(
      http.post("/api/v1/owner/accounts/:id/reset", async ({ request, params }) => {
        resets.push({ id: params.id, body: await request.json() });
        return HttpResponse.json({
          id: 1,
          accountId: 2,
          resetAt: "2026-12-04T14:00:00Z",
          resetBy: "owner",
          reason: "fresh start",
          previousStartedOn: "2026-12-03",
          startedOn: "2026-12-04",
          previousCash: 120_000,
          cash: 1_000_000,
          removed: { paper_order: 10, paper_position: 0, paper_trade: 0, paper_equity: 1 },
        });
      }),
    );
    renderApp("/v2/accounts");
    const user = userEvent.setup();

    await user.click(await screen.findByRole("button", { name: "Reset auto-swing" }));
    const confirm = screen.getByRole("button", { name: "Confirm resetting auto-swing" });
    expect(confirm).toBeDisabled();
    expect(resets).toHaveLength(0);

    await user.type(screen.getByRole("textbox", { name: "Reason for resetting auto-swing" }), "fresh start");
    await user.click(confirm);

    await waitFor(() => {
      expect(resets).toEqual([{ id: "2", body: { reason: "fresh start" } }]);
    });
    expect(await screen.findByRole("status")).toHaveTextContent(
      "Reset: starts 2026-12-04 with 10,00,000; archived 10 orders, 1 equity sessions.",
    );
  });
});
