import { screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import type { OwnerAccountRow, OwnerUser } from "@/api/schemas";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";

// Synthetic people and accounts only.
const account: OwnerAccountRow = {
  id: 2,
  name: "auto-swing",
  screen: "relative-strength-leaders",
  active: true,
  status: "ACTIVE",
  startedOn: "2026-12-03",
  initialCapital: 1_000_000,
  cash: 1_000_000,
  equity: 1_000_000,
  equitySession: null,
  returnPct: 0,
  positions: 0,
  maxPositions: 10,
  proposed: 0,
  approvedWaiting: 0,
  watchlist: 0,
  autonomySwitch: false,
  autonomous: false,
  holderUserId: null,
  holderUsername: null,
  clonedFrom: null,
};
const asha: OwnerUser = {
  id: 7,
  username: "asha",
  displayName: "Asha",
  role: "ACCOUNT_USER",
  active: true,
  mustChangePassword: true,
  lockedUntil: null,
  lastSignInAt: null,
  createdAt: "2026-12-03T10:00:00Z",
  createdBy: "owner",
  accounts: [],
};

function backend() {
  const posts: { url: string; body: unknown }[] = [];
  server.use(
    http.get("*/api/v1/owner/accounts", () =>
      HttpResponse.json({
        master: { enabled: false, changedAt: "2026-12-03T10:00:00Z", changedBy: "owner", note: null },
        accounts: [account],
      }),
    ),
    http.get("*/api/v1/owner/autonomy/events", () => HttpResponse.json([])),
    http.get("*/api/v1/owner/users", () => HttpResponse.json([asha])),
    http.post("*/api/v1/owner/users", async ({ request }) => {
      posts.push({ url: "users", body: await request.json() });
      return HttpResponse.json(
        {
          user: { ...asha, id: 8, username: "ravi", displayName: "Ravi" },
          oneTimePassword: "abcd-efgh-jkmn-pqrs",
        },
        { status: 201 },
      );
    }),
    http.post("*/api/v1/paper/accounts/:id/status", async ({ request, params }) => {
      posts.push({ url: `status ${String(params.id)}`, body: await request.json() });
      return HttpResponse.json({}, { status: 500 });
    }),
    http.post("*/api/v1/owner/accounts/:id/holder", async ({ request, params }) => {
      posts.push({ url: `holder ${String(params.id)}`, body: await request.json() });
      return HttpResponse.json({ accountId: 2, holderUserId: 7 });
    }),
  );
  return posts;
}

describe("Owner console: users and holders (ADR 0079)", () => {
  it("adds a user and shows the one-time password once", async () => {
    const posts = backend();
    renderApp("/v2/accounts");
    const user = userEvent.setup();

    const form = await screen.findByRole("form", { name: "Add user" });
    await user.type(within(form).getByLabelText("Username"), "ravi");
    await user.type(within(form).getByLabelText("Display name"), "Ravi");
    await user.click(within(form).getByRole("button", { name: "Add user" }));

    expect(await screen.findByRole("status")).toHaveTextContent("abcd-efgh-jkmn-pqrs");
    expect(posts).toContainEqual({
      url: "users",
      body: { username: "ravi", displayName: "Ravi", role: "ACCOUNT_USER" },
    });
    expect(
      within(screen.getByRole("table", { name: "Users" })).getByText("Must change password"),
    ).toBeInTheDocument();
  });

  it("assigns an account to a user and locks account switches while the platform is off", async () => {
    const posts = backend();
    renderApp("/v2/accounts");
    const user = userEvent.setup();

    expect(await screen.findByRole("switch", { name: "Autonomy for auto-swing" })).toBeDisabled();
    const holder = await screen.findByRole("combobox", { name: "Holder of auto-swing" });
    await waitFor(() => {
      expect(within(holder).getByRole("option", { name: "Asha (asha)" })).toBeInTheDocument();
    });
    await user.selectOptions(holder, "7");

    await waitFor(() => {
      expect(posts).toContainEqual({ url: "holder 2", body: { userId: 7 } });
    });
  });

  it("shows unread notifications under the bell", async () => {
    backend();
    server.use(
      http.get("*/api/v1/notifications", () =>
        HttpResponse.json({
          unread: 1,
          items: [
            {
              id: 1,
              kind: "PLATFORM_AUTONOMY_OFF",
              message: "The owner turned autonomous paper trading off.",
              link: "/v2/decision-desk?account=2",
              createdAt: "2026-12-03T10:00:00Z",
              readAt: null,
            },
          ],
        }),
      ),
    );
    renderApp("/v2/accounts");
    const user = userEvent.setup();

    await user.click(await screen.findByRole("button", { name: "Notifications, 1 unread" }));
    expect(screen.getByRole("region", { name: "Notifications list" })).toHaveTextContent(
      "The owner turned autonomous paper trading off.",
    );
  });
});

describe("Audit log (ADR 0079 slice 3)", () => {
  it("lists audit rows with who did what", async () => {
    backend();
    server.use(
      http.get("*/api/v1/owner/audit", () =>
        HttpResponse.json([
          {
            id: 1,
            at: "2026-12-03T10:00:00Z",
            actor: "owner",
            action: "ACCOUNT_HOLDER_SET",
            targetType: "PAPER_ACCOUNT",
            targetId: "2",
            accountId: 2,
            details: { from: null, to: 7 },
          },
        ]),
      ),
    );
    renderApp("/v2/accounts");

    const table = await screen.findByRole("table", { name: "Audit entries" });
    expect(table).toHaveTextContent("Account holder set");
    expect(table).toHaveTextContent("to: 7");
  });
});

describe("Account lifecycle (ADR 0079 slice 4)", () => {
  it("pauses an account and asks twice before closing", async () => {
    const posts = backend();
    renderApp("/v2/accounts");
    const user = userEvent.setup();

    await user.click(await screen.findByRole("button", { name: "Pause auto-swing" }));
    await waitFor(() => {
      expect(posts).toContainEqual({ url: "status 2", body: { status: "PAUSED" } });
    });

    await user.click(screen.getByRole("button", { name: "Close auto-swing" }));
    expect(posts.filter((p) => p.url === "status 2")).toHaveLength(1);
    await user.click(screen.getByRole("button", { name: "Confirm closing auto-swing" }));
    await waitFor(() => {
      expect(posts).toContainEqual({ url: "status 2", body: { status: "CLOSING" } });
    });
  });
});

describe("Clone and shadow accounts (ADR 0079 slice 6)", () => {
  it("clones an account with changes and lists shadow accounts read-only", async () => {
    const posts = backend();
    server.use(
      http.get("*/api/v1/owner/accounts", () =>
        HttpResponse.json({
          master: { enabled: false, changedAt: "2026-12-03T10:00:00Z", changedBy: "owner", note: null },
          accounts: [account],
          shadowAccounts: [
            {
              id: 9,
              name: "shadow-rs",
              strategyId: "relative-strength",
              strategyVersion: "2.0.0",
              startedOn: "2026-12-04",
              active: true,
              initialCapital: 1_000_000,
              equity: 1_010_000,
              equitySession: "2026-12-04",
              returnPct: 1,
              trades: 2,
              drift: 0,
              hypothesis: "synthetic",
            },
          ],
        }),
      ),
      http.post("*/api/v1/paper/accounts/:id/clone", async ({ request, params }) => {
        posts.push({ url: `clone ${String(params.id)}`, body: await request.json() });
        return HttpResponse.json({}, { status: 500 });
      }),
    );
    renderApp("/v2/accounts");
    const user = userEvent.setup();

    const shadows = await screen.findByRole("table", { name: "Shadow accounts" });
    expect(within(shadows).getByText("shadow-rs")).toBeInTheDocument();
    expect(within(shadows).queryByRole("button")).not.toBeInTheDocument();

    await user.type(screen.getByLabelText("New account name"), "auto-swing-short");
    await user.type(screen.getByLabelText("Clone holding limit"), "60");
    await user.click(screen.getByRole("button", { name: "Open clone" }));
    await waitFor(() => {
      expect(posts).toContainEqual({
        url: "clone 2",
        body: { name: "auto-swing-short", changes: { maxHold: 60 } },
      });
    });
  });
});
