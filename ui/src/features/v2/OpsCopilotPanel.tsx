/** Explain answers and the ops copilot (ADR 0082). The model reads a fact sheet built in Java;
 * numbers the facts lack are flagged. Text only: nothing here can run or change anything. */
import { useState } from "react";
import { useOpsAsk } from "@/api/queries";
import type { OpsAnswer } from "@/api/schemas";

export function AnswerView({ a, label }: { a: OpsAnswer; label: string }) {
  return (
    <div className="oc-answer" role="region" aria-label={label}>
      <div className="oc-answer-text">{a.answer.replaceAll("**", "")}</div>
      {a.unverifiedNumbers.length > 0 && (
        <div className="oc-answer-warn" role="note">
          Not in the facts, check before trusting: {a.unverifiedNumbers.join(", ")}
        </div>
      )}
      <details className="oc-answer-facts">
        <summary>
          Facts given to the model ({a.facts.length}) · {a.model ?? "model unknown"}
          {a.tier && ` · ${a.tier}`}
        </summary>
        <ul>
          {a.facts.map((f, i) => (
            <li key={i}>{f}</li>
          ))}
        </ul>
      </details>
    </div>
  );
}

const SUGGESTED = [
  "What failed today, and why?",
  "Is tonight's chain complete?",
  "Is anything stuck or slower than usual?",
] as const;

export function OpsCopilotPanel() {
  const ask = useOpsAsk();
  const [question, setQuestion] = useState("");
  const send = (q: string) => {
    const text = q.trim();
    if (text.length === 0 || ask.isPending) return;
    setQuestion(text);
    ask.mutate(text);
  };

  return (
    <div className="oc-copilot">
      <form
        className="oc-ask"
        onSubmit={(e) => {
          e.preventDefault();
          send(question);
        }}
      >
        <input
          className="oc-input"
          aria-label="Question for the ops copilot"
          placeholder="Ask about jobs, failures, services…"
          maxLength={1000}
          value={question}
          onChange={(e) => {
            setQuestion(e.target.value);
          }}
        />
        <button type="submit" className="oc-btn" disabled={ask.isPending || question.trim().length === 0}>
          {ask.isPending ? "Thinking…" : "Ask"}
        </button>
      </form>
      <div className="oc-filters" role="group" aria-label="Suggested questions">
        {SUGGESTED.map((s) => (
          <button
            key={s}
            type="button"
            className="oc-chip"
            disabled={ask.isPending}
            onClick={() => {
              send(s);
            }}
          >
            {s}
          </button>
        ))}
      </div>
      {ask.isError && <p className="oc-text-fail">{ask.error.message}</p>}
      {ask.data && <AnswerView a={ask.data} label="Copilot answer" />}
      <p className="oc-muted oc-small">
        Answers come from the local model reading the facts on this page and can take a minute or two. It
        cannot run, stop or change anything.
      </p>
    </div>
  );
}
