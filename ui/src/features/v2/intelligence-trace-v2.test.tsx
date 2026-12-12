import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import { renderApp } from "@/test/render";
import { server } from "@/test/server";

const traceId = "18979ada-470d-4b9e-9a98-a69f7be99800";
const firstSeenAt = "2026-12-09T04:00:00Z";
const headline = "Synthetic regulatory bulletin";

describe("Event intelligence trace", () => {
  it("filters recorded events and opens the stage evidence by keyboard", async () => {
    const user = userEvent.setup();
    server.use(
      http.get("*/api/v1/operations/intelligence/feeds", () => HttpResponse.json([])),
      http.get("*/api/v1/operations/intelligence/publication", () =>
        HttpResponse.json({ mode: "PROVISIONAL" }),
      ),
      http.get("*/api/v1/operations/intelligence/publication/previews", () =>
        HttpResponse.json([
          {
            traceId,
            source: "RBI",
            sourceUrl: "https://example.invalid/source",
            eventType: "REGULATORY",
            publishedAt: null,
            sourceAvailableAt: firstSeenAt,
          },
        ]),
      ),
      http.get("*/api/v1/operations/intelligence/traces", ({ request }) => {
        const source = new URL(request.url).searchParams.get("source");
        return HttpResponse.json({
          asOf: "2026-12-09T04:10:00Z",
          shadowDraftsEnabled: false,
          stages: [
            {
              stage: "ELIGIBILITY",
              count: 1,
              quarantined: 0,
              retryable: 0,
              oldestWaitingSince: null,
            },
          ],
          traces:
            source === "RBI"
              ? [
                  {
                    traceId,
                    source: "RBI",
                    title: headline,
                    subject: "Synthetic regulator",
                    eventType: "REGULATORY",
                    firstSeenAt,
                    stage: "ELIGIBILITY",
                    outcome: "PRELIMINARY",
                  },
                ]
              : [],
        });
      }),
      http.get(`*/api/v1/operations/intelligence/traces/${traceId}`, () =>
        HttpResponse.json({
          traceId,
          subject: "Synthetic regulator",
          eventType: "REGULATORY",
          resolution: "UNRESOLVED",
          provenance: {
            source: "RBI",
            title: headline,
            canonicalUrl: "https://example.invalid/source",
            licence: "fixture",
            licenceUrl: null,
            publisherTime: null,
            firstSeenAt,
            sourceAvailableAt: firstSeenAt,
          },
          stages: [
            {
              name: "SOURCE",
              state: "OBSERVED",
              startedAt: null,
              recordedAt: firstSeenAt,
              durationMs: null,
              reason: null,
            },
            {
              name: "INDEPENDENT_VERIFICATION",
              state: "NOT_RECORDED",
              startedAt: null,
              recordedAt: null,
              durationMs: null,
              reason: "Independent verification evidence is unavailable",
            },
          ],
          specialist: null,
          operator: null,
          advisories: [],
        }),
      ),
    );
    renderApp("/v2/operations/intelligence-trace");
    await screen.findByText("No traces match these filters.");
    await user.type(screen.getByRole("textbox", { name: "Source" }), "RBI");
    await user.click(screen.getByRole("button", { name: "Apply filters" }));
    const link = await screen.findByRole("link", { name: headline });
    link.focus();
    await user.keyboard("{Enter}");
    const evidence = await screen.findByRole("region", { name: "Selected event trace" });
    expect(within(evidence).getByText(/Active provisional preview/)).toBeInTheDocument();
    const stages = within(evidence).getByRole("list", { name: "Recorded stages" });
    expect(within(stages).getAllByRole("listitem")[0]).toHaveTextContent("Source collection");
    expect(within(stages).getAllByRole("listitem")[1]).toHaveTextContent("not recorded");
    expect(within(evidence).getByText(/No linked research risk advisory/)).toBeInTheDocument();
  });
  it("publishes the exact approved and independently verified draft and displays the release", async () => {
    const draftVersion = "18979ada-470d-4b9e-9a98-a69f7be99801";
    const assessment = "A synthetic policy release was observed [E1].";
    let published = false;
    const publication = {
      summary: assessment,
      releasedAt: firstSeenAt,
      mode: "STRICT",
      independentUrl: "https://evidence.example.invalid/independent",
      qualificationVersion: "fixture-v1",
    };
    server.use(
      http.get("*/api/v1/operations/intelligence/feeds", () => HttpResponse.json([])),
      http.get("*/api/v1/operations/intelligence/publication", () => HttpResponse.json({ mode: "STRICT" })),
      http.get("*/api/v1/operations/intelligence/traces", () =>
        HttpResponse.json({ asOf: firstSeenAt, shadowDraftsEnabled: false, stages: [], traces: [] }),
      ),
      http.get(`*/api/v1/operations/intelligence/traces/${traceId}`, () =>
        HttpResponse.json({
          traceId,
          subject: "Synthetic regulator",
          eventType: "REGULATORY_ACTION",
          resolution: "UNRESOLVED",
          provenance: {
            source: "RBI",
            title: headline,
            canonicalUrl: "https://example.invalid/source",
            licence: "fixture",
            licenceUrl: null,
            publisherTime: null,
            firstSeenAt,
            sourceAvailableAt: firstSeenAt,
          },
          stages: [
            {
              name: "INDEPENDENT_VERIFICATION",
              state: "VERIFIED",
              recordedAt: firstSeenAt,
              startedAt: null,
              durationMs: null,
              reason: null,
            },
            {
              name: "AURATRADE_PUBLICATION",
              state: published ? "PUBLISHED" : "NOT_REQUESTED",
              recordedAt: published ? firstSeenAt : null,
              startedAt: null,
              durationMs: null,
              reason: null,
            },
          ],
          specialist: { role: "REGULATORY", model: null, modelRunId: null, attempts: 1, draftVersion },
          operator: {
            reviewer: "fixture-reviewer",
            decision: "APPROVED",
            reason: null,
            decidedAt: firstSeenAt,
          },
          validatedRelease: published ? publication : null,
          evaluationUses: published
            ? [
                {
                  runId: 41,
                  strategyId: "fixture-swing",
                  session: "2026-12-09",
                  evaluationAsOf: "2026-12-09T05:00:00Z",
                  recommendationId: 92,
                  revision: 1,
                  recommendationPublishedAt: "2026-12-09T05:02:00Z",
                },
              ]
            : [],
          riskDecisions: published
            ? [
                {
                  auditId: 19,
                  recommendationId: 92,
                  revision: 1,
                  decidedAt: "2026-12-09T05:03:00Z",
                  outcome: "BLOCKED",
                  reason: "BELOW_MINIMUM_TRADED_VALUE",
                  marketEvidence: {
                    expectedDailySession: "2026-12-08",
                    dailySession: "2026-12-08",
                    averageTradedValue: 5000000,
                    minimumTradedValue: 10000000,
                    latestCompleteMinute: null,
                  },
                },
              ]
            : [],
          reports: published
            ? [{ reportId: 9, session: "2026-12-09", recordedAt: "2026-12-09T10:30:00Z" }]
            : [],
          advisories: [],
        }),
      ),
      http.post(`*/api/v1/operations/intelligence/publication/validated/${traceId}/${draftVersion}`, () => {
        published = true;
        return HttpResponse.json({ ...publication, releaseMode: publication.mode, traceId, draftVersion });
      }),
    );
    renderApp(`/v2/operations/intelligence-trace?trace=${traceId}`);
    await userEvent.setup().click(await screen.findByRole("button", { name: "Publish validated event" }));
    const release = await screen.findByRole("region", { name: "Validated release" });
    expect(within(release).getByText(assessment)).toBeVisible();
    expect(within(release).getByRole("link", { name: "Independent evidence" })).toBeVisible();
    expect(screen.getByText(/fixture-swing.*Run 41/)).toBeVisible();
    expect(screen.getByText(/Evaluation cutoff.*10:30:00 IST/)).toBeVisible();
    expect(screen.getByText(/Recommendation 92.*Published.*10:32:00 IST/)).toBeVisible();
    expect(screen.getByText(/below minimum traded value.*10:33:00 IST/)).toBeVisible();
    expect(screen.getByText(/Average traded value ₹50,00,000.*Minimum ₹1,00,00,000/)).toBeVisible();
    expect(screen.getByText(/Report 9.*Recorded.*16:00:00 IST/)).toBeVisible();
    expect(screen.queryByRole("button", { name: "Publish validated event" })).not.toBeInTheDocument();
  });
});
