import { act, fireEvent, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";
import { parseEntries, type BackfillPlan, type ResetOperation } from "./administration-api";

// Synthetic values only (CLAUDE.md: fixtures are synthetic).
const PAGE = "/v2/operations/administration";
const account = (id: number, name: string) => ({
  id,
  name,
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
});
const effect = (accountId: number, name: string, excluded: string | null) => ({
  accountId,
  name,
  status: "ACTIVE",
  startingCapital: 1_000_000,
  cash: 351_604.57,
  startedOn: "2026-12-04",
  restartsOn: "2026-12-23",
  resetEpoch: 0,
  autonomyOn: true,
  openDecisions: 1,
  counts: { paper_order: 10, paper_position: 9, paper_trade: 0, paper_equity: 8, paper_review: 2 },
  excluded,
});
const operation = (over: Partial<ResetOperation>): ResetOperation => ({
  id: 7,
  scope: "SELECTED",
  accountIds: [1],
  reason: "fresh start",
  requestedBy: "owner",
  status: "AWAITING_RESUME",
  phase: "DONE",
  detail: null,
  backupFile: "backups/reset-7.json.gz",
  backupSha256: "ab".repeat(32),
  resetAt: "2026-12-23T03:00:00Z",
  reconciliation: { matched: true },
  createdAt: "2026-12-23T02:59:00Z",
  updatedAt: "2026-12-23T03:00:00Z",
  actions: ["resume", "restore"],
  ...over,
});

let operations: ResetOperation[] = [];

beforeEach(() => {
  operations = [];
  server.use(
    http.get("*/api/v1/owner/accounts", () =>
      HttpResponse.json({
        master: { enabled: false, changedAt: "2026-12-03T10:00:00Z", changedBy: "owner", note: null },
        shadowAccounts: [],
        accounts: [account(1, "rs-paper"), account(2, "evidence")],
      }),
    ),
    http.get("*/api/v1/owner/portfolio-resets", () => HttpResponse.json(operations)),
    http.get("*/api/v1/calendar/coverage", () => HttpResponse.json(null, { status: 503 })),
    http.get("*/api/v1/owner/market-data/backfills", () => HttpResponse.json([])),
    http.get("*/api/v1/owner/market-data/calendar/versions", () => HttpResponse.json([])),
    http.get("*/api/v1/owner/omega-link/track-b", () =>
      HttpResponse.json({ activation: null, forecasts: [] }),
    ),
  );
});

afterEach(() => {
  vi.useRealTimers();
});

describe("Administration", () => {
  it("resets only after a preview, the exact typed text and the password", async () => {
    const sent: Record<string, unknown>[] = [];
    server.use(
      http.post("*/api/v1/owner/portfolio-resets/preview", async ({ request }) => {
        expect(await request.json()).toEqual({ all: true, accountIds: [] });
        return HttpResponse.json({
          scope: "ALL",
          accountIds: [1],
          accounts: [effect(1, "rs-paper", null), effect(2, "evidence", "protected: rehearsal evidence")],
          digest: "cd".repeat(32),
          confirmation: "RESET 1 CDCDCD",
          backupDirectory: "/backups/paper-reset",
          blockers: [],
        });
      }),
      http.post("*/api/v1/owner/portfolio-resets", async ({ request }) => {
        sent.push((await request.json()) as Record<string, unknown>);
        if (sent.length === 1) {
          return HttpResponse.json(
            { status: 403, detail: "The password is not right.", code: "REAUTHENTICATION_FAILED" },
            { status: 403 },
          );
        }
        operations = [operation({})];
        return HttpResponse.json(operation({ status: "RUNNING", phase: "DRAIN", actions: [] }), {
          status: 202,
        });
      }),
    );
    renderApp(PAGE);
    const user = userEvent.setup();
    await user.click(await screen.findByRole("radio", { name: "All eligible accounts" }));
    await user.click(screen.getByRole("button", { name: "Preview impact" }));

    const table = await screen.findByRole("table", { name: "Reset impact" });
    expect(within(table).getByRole("row", { name: /rs-paper/ })).toHaveTextContent("3,51,604.5710,00,000.00");
    expect(within(table).getByRole("row", { name: /evidence/ })).toHaveTextContent("protected");

    const go = screen.getByRole("button", { name: "Back up and reset 1 account" });
    await user.type(screen.getByLabelText("Reason"), "fresh start");
    await user.type(screen.getByLabelText("Your password"), "wrong");
    await user.type(screen.getByLabelText("Type RESET 1 CDCDCD"), "RESET 1");
    expect(go).toBeDisabled();
    await user.type(screen.getByLabelText("Type RESET 1 CDCDCD"), " CDCDCD");
    await user.click(go);
    expect(await screen.findByText("The password is not right.")).toBeInTheDocument();
    expect(sent, "a wrong password is not retried").toHaveLength(1);
    expect(screen.getByLabelText("Your password")).toHaveValue("");

    await user.type(screen.getByLabelText("Your password"), "right");
    await user.click(go);
    expect(await screen.findByText(/waiting for you to resume/)).toBeInTheDocument();
    expect(sent[1]).toMatchObject({ all: true, digest: "cd".repeat(32), confirmation: "RESET 1 CDCDCD" });
    expect(sent[1]?.requestId, "the same operation, not a second one").toBe(sent[0]?.requestId);
  });

  it("drops a preview when the scope changes and shows what blocks a reset", async () => {
    server.use(
      http.post("*/api/v1/owner/portfolio-resets/preview", () =>
        HttpResponse.json({
          scope: "SELECTED",
          accountIds: [],
          accounts: [effect(2, "evidence", "protected: rehearsal evidence")],
          digest: "cd".repeat(32),
          confirmation: "RESET 0 CDCDCD",
          backupDirectory: "/backups/paper-reset",
          blockers: ["Account 2 cannot be reset: protected"],
        }),
      ),
    );
    renderApp(PAGE);
    const user = userEvent.setup();
    await user.click(await screen.findByRole("checkbox", { name: "evidence" }));
    await user.click(screen.getByRole("button", { name: "Preview impact" }));
    expect(await screen.findByText("Account 2 cannot be reset: protected")).toBeInTheDocument();
    expect(screen.queryByLabelText("Your password")).not.toBeInTheDocument();
    await user.click(screen.getByRole("checkbox", { name: "rs-paper" }));
    expect(screen.queryByRole("table", { name: "Reset impact" })).not.toBeInTheDocument();
  });

  it("offers only the actions the server allows for an operation", async () => {
    operations = [operation({}), operation({ id: 6, status: "RESUMED", actions: [] })];
    const calls: string[] = [];
    server.use(
      http.post("*/api/v1/owner/portfolio-resets/7/:action", ({ params }) => {
        calls.push(String(params.action));
        operations = [operation({ status: "RESUMED", actions: [] })];
        return HttpResponse.json(operations[0]);
      }),
    );
    renderApp(PAGE);
    const user = userEvent.setup();
    const row = await screen.findByRole("article", { name: "Reset 7" });
    expect(within(row).getByRole("button", { name: "Restore backup" })).toBeDisabled();
    expect(within(screen.getByRole("article", { name: "Reset 6" })).queryByRole("button")).toBeNull();
    await user.click(within(row).getByRole("button", { name: "Resume accounts" }));
    await waitFor(() => {
      expect(calls).toEqual(["resume"]);
    });
    expect(await screen.findByText(/Finished; accounts resumed/)).toBeInTheDocument();
  });

  it("shows gaps and the dry run, then starts exactly that plan", async () => {
    const plan: BackfillPlan = {
      coverage: {
        provider: "UPSTOX",
        barsPerSession: null,
        totals: {
          instruments: 2,
          sessions: 3,
          expected: 6,
          stored: 4,
          missing: 2,
          leading: 0,
          unrecovered: 0,
          partial: 0,
          instrumentsWithGaps: 1,
        },
        days: [
          { date: "2026-12-16", special: false, expected: 2, stored: 1, missing: 1, unrecovered: 0 },
          { date: "2026-12-17", special: false, expected: 2, stored: 2, missing: 0, unrecovered: 0 },
        ],
        shares: [
          {
            instrumentId: 1,
            symbol: "SAMPLE",
            stored: 1,
            missing: 2,
            leading: 0,
            unrecovered: 0,
            partial: 0,
            firstStored: "2026-01-01",
            missingRanges: [{ from: "2026-12-16", to: "2026-12-18", sessions: 2 }],
          },
        ],
        sharesTruncated: false,
        notes: [],
      },
      requests: [{ from: "2026-12-16", to: "2026-12-18", instruments: 1, sessions: 2 }],
      providerCalls: 1,
      estimatedNights: 1,
      limits: { callsPerMinute: 400, callsPer30Minutes: 1600, bulkSharePercent: 50, hours: "any hour" },
      digest: "ef".repeat(32),
      blockers: [],
      warnings: ["Jobs are off in this process."],
    };
    const started: unknown[] = [];
    server.use(
      http.post("*/api/v1/owner/market-data/backfills/preview", () => HttpResponse.json(plan)),
      http.post("*/api/v1/owner/market-data/backfills", async ({ request }) => {
        started.push(await request.json());
        return HttpResponse.json([], { status: 202 });
      }),
    );
    renderApp(PAGE);
    const user = userEvent.setup();
    await user.click(await screen.findByRole("button", { name: "Market data backfill" }));
    await user.type(await screen.findByLabelText(/Symbols/), "sample");
    fireEvent.change(screen.getByLabelText("From"), { target: { value: "2026-12-16" } });
    fireEvent.change(screen.getByLabelText("To"), { target: { value: "2026-12-18" } });
    await user.click(screen.getByRole("button", { name: "Check coverage" }));
    expect(await screen.findByText("2026-12-16 to 2026-12-18")).toBeInTheDocument();
    expect(screen.getByText("Jobs are off in this process.")).toBeInTheDocument();
    expect(
      within(screen.getByRole("table", { name: "Sessions with gaps" })).getAllByRole("row"),
    ).toHaveLength(2);
    await user.click(screen.getByRole("button", { name: "Start backfill (1 calls)" }));
    await waitFor(() => {
      expect(started).toEqual([
        {
          scope: {
            interval: "DAY",
            from: "2026-12-16",
            to: "2026-12-18",
            series: ["EQ"],
            symbols: ["sample"],
            includeLeading: false,
            retryUnrecovered: false,
            includePartial: false,
          },
          digest: "ef".repeat(32),
        },
      ]);
    });
  });

  it("imports a circular only after the comparison and the owner's statement", async () => {
    const imported: { draft: { document: string; entries: unknown[] }; attested: boolean }[] = [];
    server.use(
      http.post("*/api/v1/owner/market-data/calendar/preview", () =>
        HttpResponse.json({
          year: 2031,
          nextVersion: 1,
          unchanged: false,
          documentSha256: "12".repeat(32),
          tradingDaysBefore: 0,
          tradingDaysAfter: 260,
          changes: [{ day: "2031-01-02", change: "ADDED", before: null, after: "HOLIDAY Sample day" }],
          errors: [],
          warnings: [],
          digest: "34".repeat(32),
        }),
      ),
      http.post("*/api/v1/owner/market-data/calendar/versions", async ({ request }) => {
        imported.push((await request.json()) as (typeof imported)[number]);
        return HttpResponse.json({ detail: "The calendar changed since the preview." }, { status: 409 });
      }),
    );
    renderApp(PAGE);
    const user = userEvent.setup();
    await user.click(await screen.findByRole("button", { name: "Exchange calendar" }));
    await user.type(
      await screen.findByLabelText("Address on nseindia.com"),
      "https://nseindia.com/sample.pdf",
    );
    await user.type(screen.getByLabelText("Circular number"), "NSE/TEST/1");
    fireEvent.change(screen.getByLabelText("Circular date"), { target: { value: "2030-12-10" } });
    await user.type(screen.getByLabelText("Note"), "synthetic");
    await user.upload(
      screen.getByLabelText("Circular PDF"),
      new File(["%PDF-1.4 test"], "sample.pdf", { type: "application/pdf" }),
    );
    fireEvent.change(screen.getByLabelText(/Holidays and announced/), {
      target: { value: "2031-01-02, HOLIDAY, Sample day" },
    });
    const check = screen.getByRole("button", { name: "Check and compare" });
    await waitFor(() => {
      expect(check).toBeEnabled();
    });
    await user.click(check);
    expect(await screen.findByRole("table", { name: "Calendar changes" })).toHaveTextContent("Sample day");
    const go = screen.getByRole("button", { name: "Import 2031 calendar" });
    expect(go).toBeDisabled();
    await user.click(screen.getByRole("checkbox", { name: /compared every row/ }));
    await user.click(go);
    expect(await screen.findByText("The calendar changed since the preview.")).toBeInTheDocument();
    expect(imported[0]?.attested).toBe(true);
    expect(imported[0]?.draft.document).toBe(btoa("%PDF-1.4 test"));
    expect(imported[0]?.draft.entries).toHaveLength(1);
  });

  it("reports calendar lines it cannot read instead of guessing", () => {
    const r = parseEntries(
      "2031-01-02, HOLIDAY, A\n\n02-01-2031, HOLIDAY, B\n2031-11-01, special, C, 18:00, 19:00",
    );
    expect(r.entries.map((e) => [e.day, e.kind, e.opens])).toEqual([
      ["2031-01-02", "HOLIDAY", null],
      ["2031-11-01", "SPECIAL", "18:00"],
    ]);
    expect(r.problems).toEqual([expect.stringContaining("Line 3")]);
  });

  it("activates Track B for one account and marks a late forecast as not proven", async () => {
    const sent: unknown[] = [];
    let active = false;
    const activation = () => ({
      accountId: 1,
      account: "rs-paper",
      active,
      note: "try it",
      by: "owner",
      at: "2026-12-23T03:00:00Z",
    });
    server.use(
      http.get("*/api/v1/owner/omega-link/track-b", () =>
        HttpResponse.json({
          activation: active ? activation() : null,
          forecasts: [
            {
              session: "2026-12-22",
              status: "PUBLISHED",
              reason: "ok",
              receivedAt: "2026-12-22T03:45:00Z",
              provenInTime: false,
              model: "synthetic",
              picks: ["SYN01", "SYN02"],
              outcomeStatus: null,
              hits: null,
              ndcg: null,
              top: [],
            },
          ],
        }),
      ),
      http.post("*/api/v1/owner/omega-link/track-b", async ({ request }) => {
        sent.push(await request.json());
        active = true;
        return HttpResponse.json(activation());
      }),
    );
    renderApp(PAGE);
    const user = userEvent.setup();
    await user.click(await screen.findByRole("button", { name: "Track B research" }));
    expect(await screen.findByText(/not proven/)).toBeInTheDocument();
    expect(screen.getByText("not scored")).toBeInTheDocument();
    await user.selectOptions(await screen.findByLabelText("Paper account"), "1");
    await user.type(screen.getByLabelText("Note for the audit log"), "try it");
    await user.click(screen.getByRole("button", { name: "Activate" }));
    expect(await screen.findByText(/On for rs-paper/)).toBeInTheDocument();
    expect(sent).toEqual([{ accountId: 1, active: true, note: "try it" }]);
  });

  it("shows a new Track B forecast within 30 seconds, without a reload", async () => {
    vi.useFakeTimers({ toFake: ["setInterval", "clearInterval"] });
    let picks: string[] = [];
    server.use(
      http.get("*/api/v1/owner/omega-link/track-b", () =>
        HttpResponse.json({
          activation: null,
          forecasts: picks.length
            ? [
                {
                  session: "2026-12-23",
                  status: "PUBLISHED",
                  reason: "ok",
                  receivedAt: "2026-12-23T03:00:00Z",
                  provenInTime: true,
                  model: "synthetic",
                  picks,
                  outcomeStatus: null,
                  hits: null,
                  ndcg: null,
                  top: [],
                },
              ]
            : [],
        }),
      ),
    );
    renderApp(PAGE);
    fireEvent.click(await screen.findByRole("button", { name: "Track B research" }));
    expect(await screen.findByText("Off: proposals are kept as research only.")).toBeInTheDocument();
    expect(screen.queryByText(/SYN09/)).not.toBeInTheDocument();
    picks = ["SYN09"];
    act(() => {
      vi.advanceTimersByTime(30_000);
    });
    expect(await screen.findByText(/SYN09/)).toBeInTheDocument();
  });

  it("is closed to an account user", async () => {
    server.use(
      http.get("*/api/v1/auth/me", () =>
        HttpResponse.json({
          id: 9,
          username: "holder",
          displayName: "Holder",
          role: "ACCOUNT_USER",
          mustChangePassword: false,
        }),
      ),
    );
    renderApp(PAGE);
    expect(await screen.findByText("Only an owner can use Administration.")).toBeInTheDocument();
  });
});
