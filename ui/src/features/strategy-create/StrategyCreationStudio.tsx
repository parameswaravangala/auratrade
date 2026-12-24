import { useState, type ReactNode } from "react";
import { z } from "zod";
import { Braces, Check, GitBranch, Plus, Save, Sparkles, Target, Trash2 } from "lucide-react";
import { Panel } from "@/components/Panel";

type Rule = { id: number; field: string; operator: string; value: string; group: "entry" | "exit" };
const initial: Rule[] = [
  { id: 1, field: "Close price", operator: "crosses above", value: "20-day high", group: "entry" },
  { id: 2, field: "Volume", operator: "is greater than", value: "1.5 × 20-day average", group: "entry" },
  { id: 3, field: "Close price", operator: "falls below", value: "2 × ATR(14) stop", group: "exit" },
];
const KEY = "auratrade.strategy.draft";
const draftSchema = z.object({
  name: z.string(),
  description: z.string(),
  universe: z.string(),
  horizon: z.string(),
  risk: z.string(),
  rules: z.array(
    z.object({
      id: z.number(),
      field: z.string(),
      operator: z.string(),
      value: z.string(),
      group: z.enum(["entry", "exit"]),
    }),
  ),
});
type Draft = z.infer<typeof draftSchema>;
const blank: Draft = {
  name: "New NIFTY 500 swing strategy",
  description: "Capture high-conviction price expansion with volume confirmation.",
  universe: "NIFTY 500",
  horizon: "3–15 sessions",
  risk: "0.5",
  rules: initial,
};
function kept(): Draft {
  try {
    return draftSchema.parse(JSON.parse(localStorage.getItem(KEY) ?? "null"));
  } catch {
    return blank;
  }
}
function keep(draft: Draft): boolean {
  try {
    localStorage.setItem(KEY, JSON.stringify(draft));
    return true;
  } catch {
    return false;
  }
}

export function StrategyCreationStudio() {
  const [start] = useState(kept);
  const [name, setName] = useState(start.name);
  const [description, setDescription] = useState(start.description);
  const [universe, setUniverse] = useState(start.universe);
  const [horizon, setHorizon] = useState(start.horizon);
  const [risk, setRisk] = useState(start.risk);
  const [rules, setRules] = useState(start.rules);
  const [tab, setTab] = useState<"logic" | "risk" | "review">("logic");
  const draft = { name, description, universe, horizon, risk, rules };
  const now = JSON.stringify(draft);
  const [saved, setSaved] = useState<string | null>(null);
  const [failed, setFailed] = useState(false);
  const add = (group: "entry" | "exit") => {
    setRules((r) => [
      ...r,
      {
        id: Math.max(0, ...r.map((x) => x.id)) + 1,
        field: "RSI(14)",
        operator: group === "entry" ? "is greater than" : "is less than",
        value: group === "entry" ? "55" : "45",
        group,
      },
    ]);
  };
  const update = (id: number, patch: Partial<Rule>) => {
    setRules((r) => r.map((x) => (x.id === id ? { ...x, ...patch } : x)));
  };
  return (
    <div className="grid gap-4" data-testid="strategy-creation-studio">
      <section className="relative overflow-hidden rounded-2xl border border-a/20 bg-gradient-to-br from-a/10 via-s1 to-c/5 p-5">
        <div className="flex flex-wrap items-start justify-between gap-4">
          <div>
            <div className="mb-2 flex items-center gap-2 text-[10px] font-semibold tracking-[.18em] text-a uppercase">
              <Braces size={14} /> Strategy design / 02
            </div>
            <h2 className="m-0 text-2xl font-semibold">Strategy Creation Studio</h2>
            <p className="mt-2 mb-0 max-w-3xl text-sm leading-relaxed text-tx2">
              Compose a strategy from reusable market conditions, define its risk personality and review its
              logic before validation.
            </p>
          </div>
          <span className="tag tag-a">Draft workspace</span>
        </div>
      </section>
      <div className="grid gap-4 xl:grid-cols-[minmax(0,1fr)_320px]">
        <div className="grid content-start gap-4">
          <Panel title="Strategy identity" badge={<span className="tag">Unpublished</span>}>
            <div className="grid gap-3 p-4">
              <label className="grid gap-1 text-xs text-tx3">
                Strategy name
                <input
                  value={name}
                  onChange={(e) => {
                    setName(e.target.value);
                  }}
                  className="rounded-lg border border-line2 bg-s2 px-3 py-2 text-sm text-tx"
                />
              </label>
              <label className="grid gap-1 text-xs text-tx3">
                Investment thesis
                <textarea
                  value={description}
                  onChange={(e) => {
                    setDescription(e.target.value);
                  }}
                  rows={2}
                  className="rounded-lg border border-line2 bg-s2 px-3 py-2 text-sm text-tx"
                />
              </label>
              <div className="grid gap-3 sm:grid-cols-3">
                <Field label="Universe">
                  <select
                    value={universe}
                    onChange={(e) => {
                      setUniverse(e.target.value);
                    }}
                  >
                    <option>NIFTY 500</option>
                    <option>NIFTY 200</option>
                    <option>NIFTY 100</option>
                  </select>
                </Field>
                <Field label="Holding horizon">
                  <select
                    value={horizon}
                    onChange={(e) => {
                      setHorizon(e.target.value);
                    }}
                  >
                    <option>3–15 sessions</option>
                    <option>5–20 sessions</option>
                    <option>10–30 sessions</option>
                  </select>
                </Field>
                <Field label="Risk per trade">
                  <select
                    value={risk}
                    onChange={(e) => {
                      setRisk(e.target.value);
                    }}
                  >
                    <option value="0.5">0.5%</option>
                    <option value="1">1.0%</option>
                    <option value="1.5">1.5%</option>
                  </select>
                </Field>
              </div>
            </div>
          </Panel>
          <Panel title="Strategy logic" badge={<span className="tag tag-a">Visual rule builder</span>}>
            <div className="p-4">
              <div className="mb-3 flex flex-wrap gap-2 border-b border-line">
                {(["logic", "risk", "review"] as const).map((t) => (
                  <button
                    key={t}
                    type="button"
                    onClick={() => {
                      setTab(t);
                    }}
                    className={`border-b-2 px-3 py-2 text-xs ${tab === t ? "border-a text-a" : "border-transparent text-tx3"}`}
                  >
                    {t === "logic"
                      ? "Entry & exit logic"
                      : t === "risk"
                        ? "Risk & exits"
                        : "Review & validation"}
                  </button>
                ))}
              </div>
              {tab === "logic" && (
                <div className="grid gap-4">
                  <RuleGroup
                    title="Entry conditions"
                    group="entry"
                    rules={rules}
                    onUpdate={update}
                    onAdd={() => {
                      add("entry");
                    }}
                    onDelete={(id) => {
                      setRules((r) => r.filter((x) => x.id !== id));
                    }}
                  />
                  <RuleGroup
                    title="Exit conditions"
                    group="exit"
                    rules={rules}
                    onUpdate={update}
                    onAdd={() => {
                      add("exit");
                    }}
                    onDelete={(id) => {
                      setRules((r) => r.filter((x) => x.id !== id));
                    }}
                  />
                  <div className="rounded-lg border border-line bg-s2/30 p-3 text-xs text-tx3">
                    Rule groups currently represent an AND condition. Advanced nested AND/OR groups and
                    indicator drag-connect are planned for the strategy-rules API.
                  </div>
                </div>
              )}
              {tab === "risk" && (
                <div className="grid gap-3 sm:grid-cols-2">
                  <Info label="Risk per trade" value={risk + "% of equity"} />
                  <Info label="Holding period" value={horizon} />
                  <Info label="Position direction" value="Long only" />
                  <Info label="Order model" value="Next-session open; paper only" />
                  <Info label="Protective stop" value="2 × ATR(14) or structure invalidation" />
                  <Info label="Portfolio cap" value="3 simultaneous positions" />
                </div>
              )}
              {tab === "review" && (
                <div className="grid gap-3">
                  <div className="rounded-xl border border-a/25 bg-a/5 p-3">
                    <div className="flex items-center gap-2 text-sm font-semibold text-a">
                      <Sparkles size={15} /> Strategy logic review
                    </div>
                    <p className="mt-1 mb-0 text-xs text-tx2">
                      The draft contains {rules.filter((r) => r.group === "entry").length} entry rules and{" "}
                      {rules.filter((r) => r.group === "exit").length} exit rules. Validate data availability,
                      signal timing, stop placement and out-of-sample behavior before approval.
                    </p>
                  </div>
                  <Info label="Strategy" value={name || "Untitled"} />
                  <Info label="Universe" value={universe} />
                  <Info label="Conditions" value={String(rules.length)} />
                  <Info label="Lifecycle" value="Draft → Backtest → Gate validation → Human approval" />
                </div>
              )}
            </div>
          </Panel>
          <div className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-line bg-s1 p-3">
            <span className="text-[11px] text-tx3">
              Saved drafts stay in this browser. They are not sent to the server and no strategy runs from
              them.
            </span>
            <button
              type="button"
              className="btn btn-pri"
              onClick={() => {
                const ok = keep(draft);
                setSaved(ok ? now : null);
                setFailed(!ok);
              }}
            >
              <Save size={14} /> Save local draft
            </button>
          </div>
          {failed && (
            <div role="alert" className="text-xs text-dn">
              This browser did not allow the draft to be saved.
            </div>
          )}
          {saved === now && (
            <div role="status" className="text-xs text-up">
              <Check size={14} className="mr-1 inline" /> Draft saved in this browser. It will be here when
              you come back.
            </div>
          )}
        </div>
        <div className="grid content-start gap-4">
          <Panel title="Rule palette">
            <div className="grid gap-2 p-3">
              {[
                "Price & trend",
                "Volume & liquidity",
                "Momentum oscillators",
                "Volatility & range",
                "Relative strength",
                "Market regime",
              ].map((x, i) => (
                <div
                  key={x}
                  className="flex items-center gap-2 rounded-lg border border-line bg-s2/30 p-2 text-xs"
                >
                  <span className="grid size-7 place-items-center rounded-md bg-a/10 text-a">
                    {i === 0 ? <Target size={14} /> : <GitBranch size={14} />}
                  </span>
                  {x}
                  <span className="ml-auto text-[10px] text-tx3">Library</span>
                </div>
              ))}
            </div>
          </Panel>
          <Panel title="Lifecycle & guardrails">
            <div className="grid gap-3 p-3 text-xs text-tx2">
              <Step n="01" title="Design" detail="Define universe, signals and risk." active />
              <Step n="02" title="Backtest" detail="Compare across market regimes." />
              <Step n="03" title="Validate" detail="Walk-forward and out-of-sample gate." />
              <Step n="04" title="Approve" detail="Human approval required before activation." />
              <p className="m-0 text-[11px] text-tx3">
                No direct order execution. A draft cannot bypass the strategy gate.
              </p>
            </div>
          </Panel>
        </div>
      </div>
    </div>
  );
}
function RuleGroup({
  title,
  group,
  rules,
  onUpdate,
  onAdd,
  onDelete,
}: {
  title: string;
  group: "entry" | "exit";
  rules: Rule[];
  onUpdate: (id: number, p: Partial<Rule>) => void;
  onAdd: () => void;
  onDelete: (id: number) => void;
}) {
  return (
    <section className="rounded-xl border border-line bg-s2/20 p-3">
      <div className="mb-3 flex items-center justify-between">
        <h3 className="m-0 text-xs font-semibold">{title}</h3>
        <button type="button" className="btn" onClick={onAdd}>
          <Plus size={13} /> Add condition
        </button>
      </div>
      <div className="grid gap-2">
        {rules
          .filter((r) => r.group === group)
          .map((r) => (
            <div
              key={r.id}
              className="grid gap-2 rounded-lg border border-line bg-s1 p-2 sm:grid-cols-[1fr_1fr_1fr_32px]"
            >
              <select
                value={r.field}
                onChange={(e) => {
                  onUpdate(r.id, { field: e.target.value });
                }}
              >
                <option>Close price</option>
                <option>Volume</option>
                <option>RSI(14)</option>
                <option>MACD</option>
                <option>EMA(20)</option>
                <option>ATR(14)</option>
                <option>Relative strength</option>
              </select>
              <select
                value={r.operator}
                onChange={(e) => {
                  onUpdate(r.id, { operator: e.target.value });
                }}
              >
                <option>is greater than</option>
                <option>is less than</option>
                <option>crosses above</option>
                <option>crosses below</option>
              </select>
              <input
                value={r.value}
                onChange={(e) => {
                  onUpdate(r.id, { value: e.target.value });
                }}
              />
              <button
                type="button"
                aria-label="Remove condition"
                className="btn justify-center"
                onClick={() => {
                  onDelete(r.id);
                }}
              >
                <Trash2 size={13} />
              </button>
            </div>
          ))}
      </div>
      <div className="mt-2 text-[10px] text-tx3">All conditions in this group must be true (AND).</div>
    </section>
  );
}
function Field({ label, children }: { label: string; children: ReactNode }) {
  return (
    <label className="grid gap-1 text-[11px] text-tx3">
      {label}
      {children}
    </label>
  );
}
function Info({ label, value }: { label: string; value: string }) {
  return (
    <div className="rounded-lg border border-line bg-s2/30 p-3">
      <div className="text-[10px] text-tx3">{label}</div>
      <div className="mt-1 text-xs font-medium text-tx">{value}</div>
    </div>
  );
}
function Step({
  n,
  title,
  detail,
  active = false,
}: {
  n: string;
  title: string;
  detail: string;
  active?: boolean;
}) {
  return (
    <div className="flex gap-2">
      <span
        className={`grid size-7 shrink-0 place-items-center rounded-lg border text-[10px] ${active ? "border-a/40 bg-a/10 text-a" : "border-line text-tx3"}`}
      >
        {n}
      </span>
      <div>
        <div className="font-medium">{title}</div>
        <div className="text-[10px] text-tx3">{detail}</div>
      </div>
    </div>
  );
}
