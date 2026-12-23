import { screen, within } from "@testing-library/react";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";

// Synthetic symbols only.
const PICKS = Array.from({ length: 10 }, (_, i) => `SYN${String(i).padStart(2, "0")}`);
const FORECAST = {
  session: "2018-05-17",
  status: "PUBLISHED",
  reason: "",
  receivedAt: "2018-05-17T03:20:00Z",
  provenInTime: true,
  model: "m",
  picks: PICKS,
  outcomeStatus: null,
  hits: null,
  ndcg: null,
  top: [] as string[],
};
const use = (forecast: object) => {
  server.use(
    http.get("*/api/v1/owner/omega-link/track-b", () =>
      HttpResponse.json({ activation: null, forecasts: [{ ...FORECAST, ...forecast }] }),
    ),
  );
};
const panel = async () => {
  renderApp("/v2/opportunities");
  return within(await screen.findByRole("region", { name: "Omega top 10" }));
};

describe("Omega top 10 on the Radar", () => {
  it("lists the picks in order and labels an earlier list", async () => {
    use({});
    const p = await panel();
    expect(p.getAllByRole("link").map((a) => a.textContent)).toEqual(PICKS);
    expect(p.getByText(/This is an earlier list/)).toBeVisible();
    expect(p.getAllByRole("link")[0]).toBeVisible();
  });

  it("says why there are no picks", async () => {
    use({ status: "MISSED", picks: [], provenInTime: false });
    expect((await panel()).getByText(/no forecast before 09:00/)).toBeVisible();
  });

  it("shows the outcome next to the picks", async () => {
    use({ hits: 1, top: ["SYN03", "OTHER"] });
    const p = await panel();
    expect(p.getAllByText("yes")).toHaveLength(1);
    expect(p.getByText(/1 of 10 picked/)).toBeInTheDocument();
  });
});
