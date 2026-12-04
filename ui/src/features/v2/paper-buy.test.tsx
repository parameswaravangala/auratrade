import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import type { ManualBuyPreview } from "@/api/schemas";
import { PAPER_ACCOUNT, order } from "@/test/fixtures";
import { server } from "@/test/server";
import { PaperBuyButton } from "./PaperBuyButton";

// Synthetic accounts and prices only (CLAUDE.md: fixtures are synthetic).
const preview = (over: Partial<ManualBuyPreview> = {}): ManualBuyPreview => ({
  accountId: 2,
  accountName: "my-picks",
  symbol: "ACME",
  signalDate: "2026-12-03",
  fillDate: "2026-12-04",
  decideBy: "2026-12-04T03:45:00Z",
  referencePrice: 105,
  atr: 2.5,
  atrMultiple: 3,
  stopPrice: 97.5,
  suggestedQuantity: 40,
  byRisk: 1333,
  byPositionCap: 1904,
  byCash: 40,
  equity: 1_000_000,
  cashAvailable: 4300,
  freeSlots: 9,
  estimatedValue: 4200,
  riskAmount: 300,
  blockers: [],
  warnings: [],
  ...over,
});

function renderButton(accountId?: number) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <PaperBuyButton symbol="ACME" {...(accountId === undefined ? {} : { accountId })} />
    </QueryClientProvider>,
  );
}

function backend(p: ManualBuyPreview) {
  const posts: unknown[] = [];
  server.use(
    http.get("*/api/v1/paper/accounts", () =>
      HttpResponse.json([PAPER_ACCOUNT, { ...PAPER_ACCOUNT, id: 2, name: "my-picks" }]),
    ),
    http.get("*/api/v1/paper/accounts/:id/manual-buy", ({ params }) =>
      HttpResponse.json({ ...p, accountId: Number(params.id) }),
    ),
    http.post("*/api/v1/paper/accounts/:id/manual-buy", async ({ request, params }) => {
      const body = (await request.json()) as { quantity: number; limitPrice: number | null };
      posts.push({ account: Number(params.id), ...body });
      return HttpResponse.json(
        order({
          id: 99,
          symbol: "ACME",
          accountId: Number(params.id),
          reason: "MANUAL",
          status: "APPROVED",
          quantity: 40,
          approvedQuantity: body.quantity,
          fillDate: "2026-12-04",
          limitPrice: body.limitPrice,
        }),
      );
    }),
  );
  return posts;
}

describe("Paper buy button", () => {
  it("lets the owner pick an account, lower the size, add a limit and place the order", async () => {
    const posts = backend(
      preview({ warnings: ["regime filter: Nifty 50 is not above its 200-session average"] }),
    );
    renderButton();
    const user = userEvent.setup();

    await user.click(screen.getByRole("button", { name: /Buy \(paper\)/ }));
    const panel = screen.getByRole("dialog", { name: "Paper buy ACME" });
    await user.click(await within(panel).findByRole("radio", { name: /my-picks/ }));

    expect(await within(panel).findByText(/40 shares/)).toBeInTheDocument();
    expect(within(panel).getByText(/at the open on 2026-12-04/)).toBeInTheDocument();
    expect(within(panel).getByText(/least of risk 1333, position cap 1904, cash 40/)).toBeInTheDocument();
    expect(within(panel).getByText(/Paper only/)).toBeInTheDocument();

    const qty = within(panel).getByLabelText("Quantity");
    await user.clear(qty);
    await user.type(qty, "41");
    expect(within(panel).getByText("Quantity must be 1 to 40.")).toBeInTheDocument();
    await user.clear(qty);
    await user.type(qty, "25");
    await user.type(within(panel).getByLabelText(/Limit price/), "106.5");

    const place = within(panel).getByRole("button", { name: "Place paper buy of 25 ACME" });
    expect(place).toBeDisabled(); // the regime warning must be accepted first
    await user.click(within(panel).getByRole("checkbox", { name: "Buy anyway" }));
    await user.click(place);

    await waitFor(() => {
      expect(posts).toEqual([{ account: 2, symbol: "ACME", quantity: 25, limitPrice: 106.5, note: null }]);
    });
    expect(await within(panel).findByRole("status")).toHaveTextContent(
      "Order #99 approved: 25 ACME at the open on 2026-12-04",
    );
  });

  it("shows what blocks the order and offers no way to place it", async () => {
    backend(preview({ blockers: ["ACME is already held in my-picks"], suggestedQuantity: 0 }));
    renderButton(2);
    const user = userEvent.setup();

    await user.click(screen.getByRole("button", { name: /Buy \(paper\)/ }));
    const panel = screen.getByRole("dialog", { name: "Paper buy ACME" });
    expect(within(panel).queryByRole("radio")).not.toBeInTheDocument(); // account given
    expect(await within(panel).findByText("Blocked: ACME is already held in my-picks")).toBeInTheDocument();
    expect(within(panel).queryByRole("button", { name: /Place paper buy/ })).not.toBeInTheDocument();
  });

  it("with one account, skips the picker and sizes the order at once", async () => {
    backend(preview({ accountId: 1, accountName: "rs-paper" }));
    server.use(http.get("*/api/v1/paper/accounts", () => HttpResponse.json([PAPER_ACCOUNT])));
    renderButton();
    const user = userEvent.setup();

    await user.click(screen.getByRole("button", { name: /Buy \(paper\)/ }));
    const panel = screen.getByRole("dialog", { name: "Paper buy ACME" });
    expect(await within(panel).findByText("rs-paper")).toBeInTheDocument();
    expect(within(panel).queryByRole("radio")).not.toBeInTheDocument();
    expect(await within(panel).findByRole("button", { name: "Place paper buy of 40 ACME" })).toBeEnabled();
  });
});
