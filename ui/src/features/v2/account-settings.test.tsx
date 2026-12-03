import { screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import { AccountSettingsPanel } from "./AccountSettingsPanel";
import { renderWithClient } from "@/test/render";
import { server } from "@/test/server";

// Synthetic settings only.
const v1 = {
  accountId: 1,
  version: 1,
  settings: {
    screen: "relative-strength-leaders",
    maxPositions: 10,
    riskPerTrade: 0.01,
    maxPosition: 0.2,
    atrMultiple: 3,
    maxHoldSessions: 120,
    regimeFilter: true,
    slippageBps: 5,
  },
  effectiveFrom: "2026-11-26",
  reason: "settings at opening",
  createdBy: "migration",
  createdAt: "2026-11-26T10:00:00Z",
};

describe("Settings versions (ADR 0079 slice 5)", () => {
  it("lists versions and saves a change with a reason as the next version", async () => {
    const posts: unknown[] = [];
    server.use(
      http.get("*/api/v1/paper/accounts/1/settings", () =>
        HttpResponse.json({
          currentVersion: 1,
          versions: [v1],
          screens: [{ name: "relative-strength-leaders", description: "RS", lookback: 260 }],
        }),
      ),
      http.post("*/api/v1/paper/accounts/1/settings", async ({ request }) => {
        posts.push(await request.json());
        return HttpResponse.json({
          ...v1,
          version: 2,
          settings: { ...v1.settings, maxHoldSessions: 60 },
          effectiveFrom: "2026-12-07",
          reason: "shorter hold",
          createdBy: "owner",
        });
      }),
    );
    renderWithClient(<AccountSettingsPanel accountId={1} readOnly={false} />);
    const user = userEvent.setup();

    const history = await screen.findByRole("table", { name: "Settings history" });
    expect(within(history).getByText("settings at opening")).toBeInTheDocument();

    const save = screen.getByRole("button", { name: "Save as v2" });
    expect(save).toBeDisabled(); // a reason is required
    const hold = screen.getByLabelText("Holding limit (sessions)");
    await user.clear(hold);
    await user.type(hold, "60");
    await user.type(screen.getByLabelText("Why"), "shorter hold");
    await user.click(save);

    await waitFor(() => {
      expect(posts).toEqual([{ maxHold: 60, reason: "shorter hold" }]);
    });
    expect(await screen.findByRole("status")).toHaveTextContent("applies from 2026-12-07");
  });

  it("is read-only for a closed account", async () => {
    server.use(
      http.get("*/api/v1/paper/accounts/1/settings", () =>
        HttpResponse.json({ currentVersion: 1, versions: [v1], screens: [] }),
      ),
    );
    renderWithClient(<AccountSettingsPanel accountId={1} readOnly />);
    await screen.findByRole("table", { name: "Settings history" });
    expect(screen.queryByRole("form", { name: "Change settings" })).not.toBeInTheDocument();
  });
});
