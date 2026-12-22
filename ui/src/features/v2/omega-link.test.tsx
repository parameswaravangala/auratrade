import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";

// Synthetic ids and symbols only.
const ID = "ab".repeat(32);
const STATUS = {
  enabled: true,
  fixtureAccountId: 1,
  lastAllowedSession: "2018-12-31",
  sent: { pending: 2, settled: 40, dead: 0 },
  received: { pending: 0, settled: 12, dead: 1 },
  lastSentAt: "2018-05-24T14:45:00Z",
  lastReceivedAt: "2018-05-24T14:45:00Z",
  reconciliation: { checkedAt: "2018-05-24T14:45:00Z", status: "MATCHED", issues: "" },
  limits: ["No recommendation is qualified."],
};
const ROW = {
  recommendationId: ID,
  type: "ENTER",
  symbol: "SYN05",
  weight: 0.1,
  createdAt: "2018-05-17T14:00:00Z",
  validUntil: "2018-05-21T14:00:00Z",
  eligibility: "PAPER_FIXTURE",
  state: "CLOSED",
  reason: "closed on Omega's exit",
  omegaReason: "news effect",
  entryOrderId: 7,
  exitOrderId: 9,
  forecast: null,
};

async function panel() {
  renderApp("/v2/opportunities");
  return screen.findByRole("region", { name: "Omega recommendations" });
}

describe("Omega recommendations on the Radar", () => {
  it("says the link is off instead of showing an empty list", async () => {
    expect(await within(await panel()).findByText(/The Omega link is off/)).toBeInTheDocument();
  });

  it("shows stored recommendations, labels the fixture and opens the message trail", async () => {
    server.use(
      http.get("*/api/v1/owner/omega-link/status", () => HttpResponse.json(STATUS)),
      http.get("*/api/v1/owner/omega-link/recommendations", () =>
        HttpResponse.json([
          ROW,
          {
            ...ROW,
            recommendationId: "cd".repeat(32),
            type: "ABSTENTION",
            symbol: "NONE",
            weight: null,
            validUntil: null,
            eligibility: "RESEARCH_ONLY",
            state: "ABSTAINED",
            reason: null,
            omegaReason: "no candidate beats no-action",
          },
        ]),
      ),
      http.get(`*/api/v1/owner/omega-link/trace/${ID}`, () =>
        HttpResponse.json([
          {
            direction: "omega->auratrade",
            seq: 90,
            id: "12".repeat(32),
            type: "ENTER",
            correlationId: ID,
            causationId: "34".repeat(32),
            createdAt: "2018-05-17T14:00:00Z",
            status: "APPLIED",
            reason: null,
            payload: "{}",
          },
        ]),
      ),
    );
    const region = await panel();
    expect(await within(region).findByText("Closed (test fixture)")).toBeInTheDocument();
    expect(within(region).getByText(/both sides agree/)).toBeInTheDocument();
    expect(within(region).getByText(/1 dead letters/)).toBeInTheDocument();
    expect(within(region).getByRole("note")).toHaveTextContent("say nothing about returns");
    expect(within(region).getByText("no candidate beats no-action")).toBeInTheDocument();
    const [first] = within(region).getAllByRole("button", { name: "Messages" });
    await userEvent.click(first);
    const trail = await within(region).findByRole("list", { name: "Messages about SYN05" });
    expect(trail).toHaveTextContent("from Omega · ENTER · applied");
  });

  it("shows an error when the owner endpoint refuses", async () => {
    server.use(http.get("*/api/v1/owner/omega-link/status", () => new HttpResponse(null, { status: 403 })));
    expect(await within(await panel()).findByText(/Omega link status unavailable/)).toBeInTheDocument();
  });
});
