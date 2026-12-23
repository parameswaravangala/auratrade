import { screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";

const item = (headline: string, hoursAgo: number, link: string | null = "https://news.example/a") => ({
  headline,
  link,
  at: new Date(Date.now() - hoursAgo * 3_600_000).toISOString(),
  sources: "BBC_WORLD, OILPRICE",
  publishers: 2,
});
const use = (items: object[]) => {
  server.use(
    http.get("*/api/v1/owner/omega-link/breaking", () =>
      HttpResponse.json({ madeAt: new Date().toISOString(), items }),
    ),
  );
};

describe("Breaking news strip", () => {
  it("scrolls recent headlines on any screen and can be paused", async () => {
    use([item("Synthetic oil prices fall", 1), item("No link here", 2, null), item("Yesterday", 13)]);
    renderApp("/v2/decision-desk");
    const strip = await screen.findByRole("region", { name: "Breaking news" });
    const p = within(strip);
    // The second copy that makes the loop seamless is hidden from assistive technology.
    expect(p.getAllByRole("link")).toHaveLength(1);
    expect(p.getByRole("link")).toHaveAttribute("rel", "noopener noreferrer");
    expect(p.queryByText("Yesterday")).toBeNull();
    await userEvent.click(p.getByRole("button", { name: "Pause breaking news" }));
    expect(strip).toHaveClass("v2-breaking-paused");
    expect(p.getByRole("button", { name: "Resume breaking news" })).toBeVisible();
  });

  it("takes no room when nothing is breaking", async () => {
    let asked = false;
    server.use(
      http.get("*/api/v1/owner/omega-link/breaking", () => {
        asked = true;
        return HttpResponse.json({ madeAt: null, items: [] });
      }),
    );
    renderApp("/v2/opportunities");
    await waitFor(() => {
      expect(asked).toBe(true);
    });
    expect(screen.queryByRole("region", { name: "Breaking news" })).toBeNull();
  });
});
