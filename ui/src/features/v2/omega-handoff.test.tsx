import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import { server } from "@/test/server";
import { OmegaHandoffPanel } from "./OmegaHandoffPanel";

// Synthetic run only; the identifiers and numbers are the OM-29 golden values.
const RUN = "5b1f6c0e-2c3d-4e5f-8a9b-0c1d2e3f4a5b";

function renderPanel() {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return render(
    <QueryClientProvider client={client}>
      <OmegaHandoffPanel />
    </QueryClientProvider>,
  );
}

describe("Omega research panel (OM-36)", () => {
  it("shows runner readiness and submits the allowlisted synthetic run", async () => {
    const posts: unknown[] = [];
    server.use(
      http.get("*/api/v1/owner/omega/health", () =>
        HttpResponse.json({ status: "READY", reason: "runner heartbeat current" }),
      ),
      http.post("*/api/v1/owner/omega/runs", async ({ request }) => {
        posts.push(await request.json());
        return HttpResponse.json(
          {
            runId: RUN,
            state: "ACCEPTED",
            label: "SYNTHETIC / NOT SCIENTIFICALLY VALIDATED",
            provenance: "SYNTHETIC",
            expiresAt: "2026-12-16T12:00:00Z",
          },
          { status: 202 },
        );
      }),
      http.get("*/api/v1/owner/omega/runs/:id", () =>
        HttpResponse.json({
          runId: RUN,
          state: "SUCCEEDED",
          reason: null,
          label: "SYNTHETIC / NOT SCIENTIFICALLY VALIDATED",
          provenance: "SYNTHETIC",
          expiresAt: "2026-12-16T12:00:00Z",
          output: { n: "25", engine: "omega.feasibility.power.required_n" },
          evaluatorStatus: "NOT_RUN",
        }),
      ),
    );
    renderPanel();
    const user = userEvent.setup();

    expect(await screen.findByRole("status")).toHaveTextContent("READY");
    await user.click(screen.getByRole("button", { name: "Submit synthetic run" }));

    expect(posts).toEqual([
      {
        experiment: "power.required_n",
        delta: "1.0",
        sigma: "2.0",
        alpha: "0.05",
        target: "0.8",
        direction: "upper",
        maxN: 1000,
      },
    ]);
    const status = await screen.findByRole("status", { name: "Run status" });
    expect(within(status).getByText("SUCCEEDED")).toBeInTheDocument();
    expect(within(status).getByText("25")).toBeInTheDocument();
    expect(within(status).getByText("NOT_RUN")).toBeInTheDocument();
  });

  it("keeps polling through QUEUED and RUNNING until the run succeeds", async () => {
    const states = ["QUEUED", "RUNNING", "SUCCEEDED"];
    let reads = 0;
    server.use(
      http.get("*/api/v1/owner/omega/health", () =>
        HttpResponse.json({ status: "READY", reason: "runner heartbeat current" }),
      ),
      http.post("*/api/v1/owner/omega/runs", () =>
        HttpResponse.json(
          {
            runId: RUN,
            state: "QUEUED",
            label: "SYNTHETIC / NOT SCIENTIFICALLY VALIDATED",
            provenance: "SYNTHETIC",
            expiresAt: "2026-12-16T12:00:00Z",
          },
          { status: 202 },
        ),
      ),
      http.get("*/api/v1/owner/omega/runs/:id", () => {
        const state = states[Math.min(reads, states.length - 1)] ?? "SUCCEEDED";
        reads += 1;
        return HttpResponse.json({
          runId: RUN,
          state,
          reason: null,
          label: "SYNTHETIC / NOT SCIENTIFICALLY VALIDATED",
          provenance: "SYNTHETIC",
          expiresAt: "2026-12-16T12:00:00Z",
          output: state === "SUCCEEDED" ? { n: "25", engine: "omega.feasibility.power.required_n" } : null,
          evaluatorStatus: state === "SUCCEEDED" ? "NOT_RUN" : null,
        });
      }),
    );
    renderPanel();
    const user = userEvent.setup();

    await user.click(await screen.findByRole("button", { name: "Submit synthetic run" }));

    // The first poll reads QUEUED; the panel must keep polling until SUCCEEDED (about 3 s per step).
    await waitFor(
      () => {
        expect(screen.getByRole("status", { name: "Run status" })).toHaveTextContent("SUCCEEDED");
      },
      { timeout: 10_000 },
    );
    expect(reads).toBeGreaterThanOrEqual(3);
  }, 20_000);

  it("shows a refused submission as an error and no run status", async () => {
    server.use(
      http.get("*/api/v1/owner/omega/health", () =>
        HttpResponse.json({ status: "NO_RUNNER", reason: "no heartbeat from the research runner" }),
      ),
      http.post("*/api/v1/owner/omega/runs", () =>
        HttpResponse.json({ error: "TOO_MANY_PENDING" }, { status: 429 }),
      ),
    );
    renderPanel();
    const user = userEvent.setup();

    await user.click(await screen.findByRole("button", { name: "Submit synthetic run" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("The run was not accepted");
    expect(screen.queryByRole("status", { name: "Run status" })).not.toBeInTheDocument();
  });

  it("shows an unavailable runner without inventing a healthy state", async () => {
    server.use(
      http.get("*/api/v1/owner/omega/health", () =>
        HttpResponse.json({ status: "UNAVAILABLE", reason: "signing key missing" }),
      ),
    );
    renderPanel();

    await waitFor(() => {
      expect(screen.getByRole("status")).toHaveTextContent("UNAVAILABLE");
    });
    expect(screen.getByRole("status")).not.toHaveTextContent("READY");
  });

  it("keeps polling through QUEUED and RUNNING and shows n only once verified", async () => {
    const sequence = ["QUEUED", "RUNNING", "SUCCEEDED"];
    let reads = 0;
    server.use(
      http.get("*/api/v1/owner/omega/health", () =>
        HttpResponse.json({ status: "READY", reason: "runner heartbeat current" }),
      ),
      http.post("*/api/v1/owner/omega/runs", () =>
        HttpResponse.json(
          {
            runId: RUN,
            state: "QUEUED",
            label: "SYNTHETIC / NOT SCIENTIFICALLY VALIDATED",
            provenance: "SYNTHETIC",
            expiresAt: "2026-12-16T12:00:00Z",
          },
          { status: 202 },
        ),
      ),
      http.get("*/api/v1/owner/omega/runs/:id", () => {
        const state = sequence[Math.min(reads, sequence.length - 1)];
        reads += 1;
        const succeeded = state === "SUCCEEDED";
        return HttpResponse.json({
          runId: RUN,
          state,
          reason: null,
          label: "SYNTHETIC / NOT SCIENTIFICALLY VALIDATED",
          provenance: "SYNTHETIC",
          expiresAt: "2026-12-16T12:00:00Z",
          output: succeeded ? { n: "25", engine: "omega.feasibility.power.required_n" } : null,
          evaluatorStatus: "NOT_RUN",
        });
      }),
    );
    renderPanel();
    const user = userEvent.setup();
    await user.click(await screen.findByRole("button", { name: "Submit synthetic run" }));

    const status = await screen.findByRole("status", { name: "Run status" }, { timeout: 12000 });
    await waitFor(
      () => {
        expect(within(status).getByText("SUCCEEDED")).toBeInTheDocument();
      },
      { timeout: 12000 },
    );
    expect(reads).toBeGreaterThanOrEqual(3);
    expect(within(status).getByText("25")).toBeInTheDocument();
  }, 30000);

  it("clears the previous run when a new submission is refused", async () => {
    let refuse = false;
    server.use(
      http.get("*/api/v1/owner/omega/health", () =>
        HttpResponse.json({ status: "READY", reason: "runner heartbeat current" }),
      ),
      http.post("*/api/v1/owner/omega/runs", () =>
        refuse
          ? HttpResponse.json({ error: "TOO_MANY_PENDING" }, { status: 429 })
          : HttpResponse.json(
              {
                runId: RUN,
                state: "SUCCEEDED",
                label: "SYNTHETIC / NOT SCIENTIFICALLY VALIDATED",
                provenance: "SYNTHETIC",
                expiresAt: "2026-12-16T12:00:00Z",
              },
              { status: 202 },
            ),
      ),
      http.get("*/api/v1/owner/omega/runs/:id", () =>
        HttpResponse.json({
          runId: RUN,
          state: "SUCCEEDED",
          reason: null,
          label: "SYNTHETIC / NOT SCIENTIFICALLY VALIDATED",
          provenance: "SYNTHETIC",
          expiresAt: "2026-12-16T12:00:00Z",
          output: { n: "25", engine: "omega.feasibility.power.required_n" },
          evaluatorStatus: "NOT_RUN",
        }),
      ),
    );
    renderPanel();
    const user = userEvent.setup();
    await user.click(await screen.findByRole("button", { name: "Submit synthetic run" }));
    expect(await screen.findByRole("status", { name: "Run status" })).toBeInTheDocument();

    refuse = true;
    await user.click(screen.getByRole("button", { name: "Submit synthetic run" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("The run was not accepted");
    expect(screen.queryByRole("status", { name: "Run status" })).not.toBeInTheDocument();
  });
});
