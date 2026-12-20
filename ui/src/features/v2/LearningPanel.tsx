import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { z } from "zod";
import { getJson } from "@/api/client";
import { istWhen } from "./jobs-format";
const endpoint = "/api/v1/operations/learning";
const settings = z.object({
  autoTrain: z.boolean(),
  minimumInstruments: z.number(),
  minimumSamples: z.number(),
  lookbackDays: z.number(),
  cadenceDays: z.number(),
  holdoutPct: z.number(),
});
const item = z.object({
  id: z.number(),
  revision: z.number(),
  cutoff: z.string(),
  createdAt: z.string(),
  policy: settings,
  decision: z.string().nullish(),
  reason: z.string().nullish(),
  reviewer: z.string().nullish(),
  reviewedAt: z.string().nullish(),
  result: z.object({
    algorithm: z.string(),
    state: z.string(),
    train: z.number(),
    holdout: z.number(),
    baselineBrier: z.number().nullish(),
    candidateBrier: z.number().nullish(),
    company: z.number(),
    macro: z.number(),
    globalNews: z.number(),
    failures: z.number(),
    weights: z.array(z.number()),
  }),
});
const history = z.object({
  executionEnabled: z.boolean(),
  policy: settings.extend({ revision: z.number() }),
  items: z.array(item),
});
const observations = z.array(
  z.object({
    date: z.string(),
    breadth: z.number(),
    instruments: z.number(),
    company: z.number(),
    macro: z.number(),
    globalNews: z.number(),
    failures: z.number(),
    examples: z.array(z.number()),
  }),
);
const states: Record<string, string> = {
  INSUFFICIENT_HISTORY: "Needs more history",
  ONE_CLASS: "Training labels all match",
  LOWER_ERROR: "Lower error than baseline",
  NO_IMPROVEMENT: "No improvement",
};
export function LearningPanel({ configure, openJobs }: { configure: () => void; openJobs: () => void }) {
  const [pages, setPages] = useState<number[]>([]);
  const before = pages.at(-1);
  const q = useQuery({
    queryKey: ["experiments", before],
    queryFn: ({ signal }) =>
      getJson(endpoint + (before ? "?before=" + String(before) : ""), history, { signal }),
    refetchInterval: 30000,
  });
  const p = q.data?.policy;
  const items = q.data?.items ?? [];
  const last = items.at(-1);
  return (
    <section className="jobTools workspace">
      <div className="jobLine">
        <h2>Learning lab</h2>
        <button onClick={configure}>Configure training</button>
        <button onClick={openJobs}>Jobs &amp; history</button>
        <button
          onClick={() => {
            void q.refetch();
          }}
        >
          Refresh
        </button>
      </div>
      <p>
        Research only · Predict whether more than half of eligible instruments close above their opening price
        on the next observed day. Experiments cannot place orders or publish models.
      </p>
      {q.isPending && <p>Loading experiments…</p>}
      {q.isError && <p role="alert">Experiment history unavailable. Refresh to retry.</p>}
      {p && (
        <>
          <div className="jobEntry">
            <div>
              <strong>
                Policy v{p.revision} ·{" "}
                {!q.data?.executionEnabled
                  ? "Job execution disabled"
                  : p.autoTrain
                    ? "Automatic training on"
                    : "Training off"}
              </strong>
              <p>
                {p.cadenceDays === 1 ? "Daily" : "Every " + String(p.cadenceDays) + " days"} ·{" "}
                {p.lookbackDays} calendar days · At least {p.minimumInstruments}{" "}
                {p.minimumInstruments === 1 ? "instrument" : "instruments"} per day and {p.minimumSamples}{" "}
                labeled samples · {p.holdoutPct}% held out
              </p>
              {!q.data?.executionEnabled && (
                <p className="holdNote">
                  The server has disabled jobs. You can still edit policies and review saved experiments.
                </p>
              )}
              {p.autoTrain && q.data?.executionEnabled && (
                <p>
                  Checked hourly. Find shadow-learning under Jobs &amp; audit to inspect holds or run a due
                  experiment.
                </p>
              )}
            </div>
          </div>
          <details>
            <summary>How evidence and scores work</summary>
            <p>
              The fit uses same-day Upstox daily candles recorded by midnight IST, event counts available by
              that cutoff and completed job failures. Late arrivals, quarantined material and days below the
              coverage threshold are excluded. The next eligible date may skip market sessions.
            </p>
            <p>
              Logistic regression is trained on the oldest samples. The newest samples compare its probability
              estimates with the training frequency. Lower Brier scores mean smaller squared errors. These
              retrospective scores do not establish profitability.
            </p>
          </details>
          <h3>Experiment history</h3>
          {!items.length && (
            <p>
              No experiments on this page. A completed run records a snapshot even when history is
              insufficient.
            </p>
          )}
          {items.map((i) => (
            <Experiment key={i.id} run={i} />
          ))}
          <div className="jobLine">
            {pages.length > 0 && (
              <button
                onClick={() => {
                  setPages(pages.slice(0, -1));
                }}
              >
                Newer runs
              </button>
            )}
            {items.length === 20 && last && (
              <button
                onClick={() => {
                  setPages([...pages, last.id]);
                }}
              >
                Older runs
              </button>
            )}
          </div>
        </>
      )}
    </section>
  );
}
function Experiment({ run }: { run: z.infer<typeof item> }) {
  const r = run.result;
  const client = useQueryClient();
  const [show, setShow] = useState(false);
  const [decision, setDecision] = useState("REJECT");
  const [reason, setReason] = useState("");
  const source = endpoint + "/" + String(run.id);
  const data = useQuery({
    queryKey: ["observations", run.id],
    queryFn: ({ signal }) => getJson(source + "/observations", observations, { signal }),
    enabled: show,
  });
  const review = useMutation({
    mutationFn: () =>
      getJson(source + "/review", z.object({ decision: z.string() }), {
        method: "POST",
        contentType: "application/json",
        body: JSON.stringify({ decision, reason: reason.trim() }),
      }),
    onSettled: () => client.invalidateQueries({ queryKey: ["experiments"] }),
  });
  const fitted = r.candidateBrier != null;
  return (
    <article className="opsRecord">
      <div className="jobLine">
        <strong>
          #{run.id} · {states[r.state] ?? r.state}
        </strong>
        <p>
          Through {run.cutoff} · Policy v{run.revision} · {r.algorithm}
        </p>
      </div>
      <p>
        {fitted ? "Training" : "Available training pairs"} {r.train} · Held out {r.holdout} · Company events{" "}
        {r.company} · Macro {r.macro} · Global {r.globalNews} · Failed or partial jobs {r.failures}
      </p>
      {fitted ? (
        <p>
          Model Brier {r.candidateBrier?.toFixed(4)} · Baseline Brier {r.baselineBrier?.toFixed(4)}
        </p>
      ) : (
        <p className="holdNote">
          No model fitted. Check sample coverage, available labels and the minimum of{" "}
          {run.policy.minimumSamples} pairs.
        </p>
      )}
      <button
        aria-expanded={show}
        onClick={() => {
          setShow(!show);
        }}
      >
        {show ? "Hide inputs" : "Inspect frozen inputs"}
      </button>
      {show && (
        <>
          <p>
            Recorded {istWhen(run.createdAt)} · {run.policy.lookbackDays} days · Minimum instruments{" "}
            {run.policy.minimumInstruments} · Holdout {run.policy.holdoutPct}%
          </p>
          {fitted && (
            <p>
              Weights (intercept, breadth, company, macro, global, failures) ·{" "}
              {r.weights.map((v) => v.toFixed(4)).join(" / ")}
            </p>
          )}
          {data.isPending && <p>Loading observations…</p>}
          {data.isError && <p role="alert">Snapshot unavailable.</p>}
          {data.data && (
            <>
              <a
                download={"experiment-" + String(run.id) + ".json"}
                href={
                  "data:application/json;charset=utf-8," +
                  encodeURIComponent(JSON.stringify({ run, observations: data.data }, null, 2))
                }
              >
                Export snapshot
              </a>
              <div className="observationTable">
                <table className="oc-table">
                  <thead>
                    <tr>
                      {[
                        "Date",
                        "Instruments",
                        "Up",
                        "Company",
                        "Macro",
                        "Global",
                        "Failures",
                        "Example document IDs",
                      ].map((h) => (
                        <th key={h}>{h}</th>
                      ))}
                    </tr>
                  </thead>
                  <tbody>
                    {data.data.map((d) => (
                      <tr key={d.date}>
                        <td>{d.date}</td>
                        <td>{d.instruments}</td>
                        <td>{(100 * d.breadth).toFixed(1)}%</td>
                        <td>{d.company}</td>
                        <td>{d.macro}</td>
                        <td>{d.globalNews}</td>
                        <td>{d.failures}</td>
                        <td>{d.examples.join(", ") || "—"}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </>
          )}
        </>
      )}
      {run.decision ? (
        <p role="status">
          {run.decision} · {run.reviewer} · {istWhen(run.reviewedAt)} · {run.reason}
        </p>
      ) : (
        fitted && (
          <details>
            <summary>Record a research decision</summary>
            <p>Final for this snapshot. Both outcomes preserve the record.</p>
            <form
              className="jobLine"
              onSubmit={(e) => {
                e.preventDefault();
                if (!review.isPending && !review.isSuccess && reason.trim().length >= 3) review.mutate();
              }}
            >
              <select
                aria-label="Decision"
                value={decision}
                onChange={(e) => {
                  setDecision(e.target.value);
                }}
              >
                <option value="REJECT">Reject candidate</option>
                <option value="RETAIN">Retain for research</option>
              </select>
              <input
                aria-label="Review reason"
                placeholder="Review reason"
                required
                maxLength={240}
                value={reason}
                onChange={(e) => {
                  setReason(e.target.value);
                }}
              />
              <button
                type="submit"
                disabled={review.isPending || review.isSuccess || reason.trim().length < 3}
              >
                Record decision
              </button>
            </form>
            {review.isError && <p role="alert">{review.error.message}</p>}
          </details>
        )
      )}
    </article>
  );
}
