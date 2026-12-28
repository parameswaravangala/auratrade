import { screen, within } from "@testing-library/react";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";

// Synthetic symbols only.
const row = {
  instrumentId: 1,
  symbol: "SYN01",
  action: "HOLD",
  quantity: 0,
  held: 50,
  price: 101,
  live: true,
  dayChange: 0.01,
  reason: "No news that changes the picture.",
  headline: null,
  link: null,
  source: null,
  newsAt: null,
};
const panel = async (body: object) => {
  server.use(
    http.get("*/api/v1/paper/accounts/:id/suggestions", ({ params }) =>
      HttpResponse.json({
        accountId: Number(params.id),
        asOf: "2018-05-17T05:00:00Z",
        newsReceivedAt: "2018-05-17T04:59:00Z",
        ...body,
      }),
    ),
  );
  renderApp("/v2/opportunities?horizon=news");
  return within(await screen.findByRole("region", { name: "Your holdings" }));
};

describe("holding suggestions on the Radar", () => {
  it("puts what is at risk first and says what, how much and why", async () => {
    const p = await panel({
      suggestions: [
        row,
        { ...row, instrumentId: 2, symbol: "SYN02", action: "ADD", quantity: 36, reason: "Good news." },
        {
          ...row,
          instrumentId: 3,
          symbol: "SYN03",
          action: "EXIT",
          quantity: 50,
          dayChange: null,
          reason: "Serious bad news.",
          headline: "Synthetic forensic audit",
          link: "https://example.com/a",
          source: "ET_INDUSTRY",
          newsAt: "2018-05-17T04:30:00Z",
        },
        { ...row, instrumentId: 4, symbol: "SYN04", action: "REDUCE", quantity: 25, dayChange: -0.05 },
      ],
    });
    const rows = (await p.findAllByRole("row")).slice(1).map((r) => r.textContent);
    expect(rows.map((r) => r.slice(0, 5))).toEqual(["SYN03", "SYN04", "SYN02", "SYN01"]);
    expect(rows[0]).toContain("Consider selling all 50");
    expect(rows[0]).toContain("not live");
    expect(rows[0]).toContain("ET INDUSTRY · 2018-05-17 10:00 IST");
    expect(rows[1]).toContain("Consider selling 25");
    expect(rows[1]).toContain("-5.0% today");
    expect(rows[2]).toContain("Consider adding up to 36");
    expect(rows[3]).toContain("Keep");
    expect(p.getByRole("link", { name: "Synthetic forensic audit" })).toHaveAttribute(
      "href",
      "https://example.com/a",
    );
    expect(p.getByText(/no orders placed/)).toBeVisible();
  });

  it("says plainly when nothing is held or no news has come", async () => {
    const p = await panel({ suggestions: [] });
    expect(await p.findByText(/holds no shares, so there is nothing to suggest/)).toBeVisible();
  });

  it("says when only prices and stops could be considered", async () => {
    const p = await panel({ newsReceivedAt: null, suggestions: [{ ...row, price: null, dayChange: null }] });
    expect(await p.findByText(/No company news has been received yet/)).toBeVisible();
    expect(p.getByText("Not known")).toBeVisible();
  });
});
