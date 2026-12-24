import { useState } from "react";
import { Orbit } from "lucide-react";
import { useMe, useOmegaHealth, useOmegaRun, useOmegaSubmit } from "@/api/queries";
import { OmegaReviewPanel } from "./OmegaReviewPanel";

/** The one experiment the runner allows; the form only fills its parameters. */
const EXPERIMENT = "power.required_n";

/**
 * OM-36 synthetic research runner (owner only). Submits one allowlisted synthetic run through the
 * signed handoff and shows its state. A result is never evidence: the evaluator has not run, and
 * every run is labelled synthetic.
 */
export function OmegaWorkspace() {
  const me = useMe();
  if (me.isPending)
    return (
      <p role="status" className="p-6">
        Checking access…
      </p>
    );
  if (me.data?.role !== "OWNER") return <p className="p-6">Omega Research requires owner access.</p>;
  return (
    <main className="dd-root omega">
      <header>
        <Orbit size={34} />
        <div>
          <small>RESEARCH ONLY / NO ORDERS</small>
          <h1>Omega Research</h1>
        </div>
      </header>
      <OmegaReviewPanel />
      <OmegaHandoffPanel />
    </main>
  );
}
export function OmegaHandoffPanel() {
  const health = useOmegaHealth();
  const submit = useOmegaSubmit();
  const [runId, setRunId] = useState<string | null>(null);
  const run = useOmegaRun(runId);
  const [delta, setDelta] = useState("1.0");
  const [sigma, setSigma] = useState("2.0");
  const [alpha, setAlpha] = useState("0.05");
  const [target, setTarget] = useState("0.8");
  const [direction, setDirection] = useState("upper");
  const [maxN, setMaxN] = useState("1000");

  return (
    <section className="dd-card omegaCard" aria-label="Omega research">
      <h2 className="dd-h2">Omega research (synthetic)</h2>
      <p className="dd-note">
        Synthetic demonstrator only. A result is not evidence: the evaluator has not run, so every result
        shows NOT_RUN.
      </p>

      {health.isPending && <p className="dd-note">Checking the runner…</p>}
      {health.isError && <p className="dd-error">The runner status could not be loaded.</p>}
      {health.data && (
        <p className="dd-note" role="status">
          Runner: <b>{health.data.status}</b> ({health.data.reason})
        </p>
      )}

      <form
        className="oc-user-form"
        aria-label="Submit synthetic run"
        onSubmit={(e) => {
          e.preventDefault();
          const parsedMax = Number(maxN);
          submit.mutate(
            { experiment: EXPERIMENT, delta, sigma, alpha, target, direction, maxN: parsedMax },
            {
              onSuccess: (receipt) => {
                setRunId(receipt.runId);
              },
              onError: () => {
                // A refused submit must not leave the previous run looking current.
                setRunId(null);
              },
            },
          );
        }}
      >
        <p className="dd-label">Required sample size · {EXPERIMENT}</p>
        <label>
          <span className="dd-label">Delta</span>
          <input
            required
            value={delta}
            onChange={(e) => {
              setDelta(e.target.value);
            }}
          />
          <small aria-hidden="true">Effect size</small>
        </label>
        <label>
          <span className="dd-label">Sigma</span>
          <input
            required
            value={sigma}
            onChange={(e) => {
              setSigma(e.target.value);
            }}
          />
          <small aria-hidden="true">Standard deviation</small>
        </label>
        <label>
          <span className="dd-label">Alpha</span>
          <input
            required
            value={alpha}
            onChange={(e) => {
              setAlpha(e.target.value);
            }}
          />
          <small aria-hidden="true">Significance level</small>
        </label>
        <label>
          <span className="dd-label">Target</span>
          <input
            required
            value={target}
            onChange={(e) => {
              setTarget(e.target.value);
            }}
          />
          <small aria-hidden="true">Desired power</small>
        </label>
        <label>
          <span className="dd-label">Direction</span>
          <select
            value={direction}
            onChange={(e) => {
              setDirection(e.target.value);
            }}
          >
            <option value="upper">upper</option>
            <option value="lower">lower</option>
          </select>
          <small aria-hidden="true">Test tail</small>
        </label>
        <label>
          <span className="dd-label">Max n</span>
          <input
            required
            type="number"
            min={1}
            max={1000000}
            value={maxN}
            onChange={(e) => {
              setMaxN(e.target.value);
            }}
          />
          <small aria-hidden="true">Sample size limit</small>
        </label>
        <button type="submit" className="oc-switch" disabled={submit.isPending}>
          Submit synthetic run
        </button>
      </form>

      {submit.error && (
        <p className="dd-error" role="alert">
          The run was not accepted: {submit.error.message}
        </p>
      )}

      {run.data && (
        <div className="oc-issued" role="status" aria-label="Run status">
          <p>
            Run <code>{run.data.runId}</code>: <b>{run.data.state}</b>
            {run.data.reason ? ` (${run.data.reason})` : ""}
          </p>
          {run.data.state === "SUCCEEDED" && run.data.output?.n && run.data.output.engine && (
            <p>
              n = <b>{run.data.output.n}</b> via <code>{run.data.output.engine}</code>
            </p>
          )}
          <p>
            Evaluator: <b>{run.data.evaluatorStatus ?? "not reported"}</b> · {run.data.label} ·{" "}
            {run.data.provenance}
          </p>
          {(run.data.state === "INVALID" || run.data.state === "UNAVAILABLE") && (
            <button type="button" className="oc-switch" onClick={() => void run.refetch()}>
              Check again
            </button>
          )}
        </div>
      )}
      {run.isError && (
        <p className="dd-error" role="alert">
          The run status could not be loaded.
        </p>
      )}
    </section>
  );
}
