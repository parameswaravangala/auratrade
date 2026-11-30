import { useState } from "react";
import { Activity, CalendarDays, CheckCircle2, FlaskConical, Layers3, Play, ShieldCheck } from "lucide-react";
import { useScreens, useShortlist, usePortfolio, type PortfolioParams } from "@/api/queries";
import { Panel } from "@/components/Panel";
import { ErrorState, Loading } from "@/components/States";
import { BacktestResult } from "@/features/playbooks/BacktestResult";

const DEFAULTS = { from: "2021-01-01", atrMultiple: 2, maxHold: 15, riskPct: 0.5, maxPositions: 3, regime: false, costs: true };
type Draft = typeof DEFAULTS & { to: string };

export function BacktestStudio() {
  const screens = useScreens();
  const available = screens.data ?? [];
  const dateProbe = useShortlist(selected[0]);
  const latestSession = dateProbe.data?.asOf;
  const [selected, setSelected] = useState<string[]>([]);
  const [draft, setDraft] = useState<Draft>({ ...DEFAULTS, to: "" });
  const [submitted, setSubmitted] = useState<PortfolioParams[]>([]);
  const [tab, setTab] = useState<"overview" | "results">("overview");
  const params = [0, 1, 2, 3].map((i) => submitted[i] ?? null);
  const q0 = usePortfolio(params[0]), q1 = usePortfolio(params[1]), q2 = usePortfolio(params[2]), q3 = usePortfolio(params[3]);
  const queries = [q0, q1, q2, q3];
  const running = queries.some((q, i) => submitted[i] && q.isFetching);
  const completed = queries.filter((q, i) => submitted[i] && q.isSuccess).length;
  const failed = queries.filter((q, i) => submitted[i] && q.isError).length;
  const toggle = (name: string) => setSelected((old) => old.includes(name) ? old.filter((x) => x !== name) : old.length < 4 ? [...old, name] : old);
  const run = () => {
    const to = draft.to || latestSession;
    if (!to || selected.length === 0) return;
    setSubmitted(selected.map((screen) => ({ screen, from: draft.from, to, atrMultiple: draft.atrMultiple, maxHold: draft.maxHold, regime: draft.regime, riskPct: draft.riskPct, maxPositions: draft.maxPositions, costs: draft.costs })));
    setTab("results");
  };

  return <div className="grid gap-4" data-testid="backtest-studio">
    <section className="relative overflow-hidden rounded-2xl border border-a/20 bg-gradient-to-br from-a/10 via-s1 to-c/5 p-5">
      <div className="pointer-events-none absolute -right-12 -top-20 size-64 rounded-full border border-a/10" />
      <div className="relative flex flex-wrap items-start justify-between gap-4">
        <div className="max-w-3xl">
          <div className="mb-2 flex items-center gap-2 text-[10px] font-semibold tracking-[.18em] text-a uppercase"><FlaskConical size={14}/> Research workbench / 01</div>
          <h2 className="m-0 text-2xl font-semibold tracking-tight">Backtest Studio</h2>
          <p className="mt-2 mb-0 text-sm leading-relaxed text-tx2">Run independent strategy simulations against the same historical window. Compare performance, drawdown and consistency before a strategy enters validation.</p>
        </div>
        <div className="rounded-xl border border-line bg-s1/70 px-4 py-3"><div className="text-[10px] text-tx3">Execution model</div><div className="mt-1 flex items-center gap-2 text-sm font-semibold"><Layers3 size={15} className="text-a"/> Parallel batch</div><div className="mt-1 text-[10px] text-tx3">Up to 4 concurrent runs</div></div>
      </div>
      <div className="mt-5 grid grid-cols-2 gap-2 sm:grid-cols-4">
        <Metric label="Selected" value={String(selected.length)} note="strategies"/>
        <Metric label="Completed" value={String(completed)} note="runs"/>
        <Metric label="Running" value={String(queries.filter((q,i)=>submitted[i]&&q.isFetching).length)} note="in parallel"/>
        <Metric label="Failed" value={String(failed)} note="runs"/>
      </div>
    </section>

    <div className="flex flex-wrap gap-2 border-b border-line">
      {(["overview","results"] as const).map((t) => <button key={t} type="button" onClick={()=>setTab(t)} className={`border-b-2 px-3 py-2 text-xs ${tab===t?"border-a text-a":"border-transparent text-tx3"}`}>{t==="overview"?"Configure batch":"Comparison & results"}</button>)}
    </div>

    {tab === "overview" ? <div className="grid gap-4 xl:grid-cols-[minmax(0,1.1fr)_minmax(300px,.9fr)]">
      <Panel title="Strategy selection" badge={<span className="tag">{available.length} available</span>}>
        {screens.isPending ? <Loading/> : screens.isError ? <ErrorState error={screens.error} onRetry={()=>void screens.refetch()}/> :
          <div className="grid gap-2 p-4">
            <p className="m-0 text-xs text-tx3">Select up to four registered screens. Each runs independently with identical portfolio assumptions and dates.</p>
            {available.map((s)=> <button key={s.name} type="button" onClick={()=>toggle(s.name)} className={`flex items-start gap-3 rounded-xl border p-3 text-left transition ${selected.includes(s.name)?"border-a/50 bg-a/10":"border-line bg-s2/30 hover:border-line2"}`}>
              <span className={`mt-0.5 grid size-5 place-items-center rounded-md border ${selected.includes(s.name)?"border-a bg-a text-white":"border-line2"}`}>{selected.includes(s.name)&&<CheckCircle2 size={13}/>}</span>
              <span className="min-w-0 flex-1"><span className="block text-sm font-semibold">{s.name}</span><span className="mt-1 block text-xs leading-relaxed text-tx3">{s.description}</span><span className="mt-2 block text-[10px] text-tx3">Lookback: {s.lookback} sessions</span></span>
            </button>)}
            {available.length===0&&<p className="text-xs text-tx3">No registered screens returned by the backend.</p>}
          </div>}
      </Panel>
      <Panel title="Simulation protocol" badge={<span className="tag tag-g">Shared assumptions</span>}>
        <div className="grid grid-cols-2 gap-3 p-4">
          <Field label="Start date"><input type="date" value={draft.from} onChange={e=>setDraft({...draft,from:e.target.value})}/></Field>
          <Field label="End date"><input type="date" value={draft.to || latestSession || ""} onChange={e=>setDraft({...draft,to:e.target.value})}/><span className="text-[10px]">Default: latest available session {latestSession ?? (dateProbe.isFetching?"loading…":"not available")}</span></Field>
          <Field label="Stop · ATR(14)"><select value={draft.atrMultiple} onChange={e=>setDraft({...draft,atrMultiple:Number(e.target.value)})}><option value={1.5}>1.5×</option><option value={2}>2×</option><option value={2.5}>2.5×</option><option value={3}>3×</option></select></Field>
          <Field label="Max holding"><select value={draft.maxHold} onChange={e=>setDraft({...draft,maxHold:Number(e.target.value)})}><option value={5}>5 sessions</option><option value={10}>10 sessions</option><option value={15}>15 sessions</option><option value={20}>20 sessions</option></select></Field>
          <Field label="Risk per trade"><select value={draft.riskPct} onChange={e=>setDraft({...draft,riskPct:Number(e.target.value)})}><option value={0.5}>0.5%</option><option value={1}>1%</option><option value={2}>2%</option></select></Field>
          <Field label="Concurrent positions"><select value={draft.maxPositions} onChange={e=>setDraft({...draft,maxPositions:Number(e.target.value)})}><option value={3}>3</option><option value={5}>5</option><option value={10}>10</option></select></Field>
          <label className="col-span-2 flex items-center gap-2 text-xs text-tx2"><input type="checkbox" checked={draft.costs} onChange={e=>setDraft({...draft,costs:e.target.checked})}/> Include charges and slippage</label>
          <label className="col-span-2 flex items-center gap-2 text-xs text-tx2"><input type="checkbox" checked={draft.regime} onChange={e=>setDraft({...draft,regime:e.target.checked})}/> Apply Nifty 50 regime filter</label>
          <div className="col-span-2 rounded-lg border border-line bg-s2/30 p-3 text-[11px] leading-relaxed text-tx3"><ShieldCheck size={13} className="mr-1 inline text-a"/> Identical assumptions are applied to every selected strategy. Simulations are research-only; no orders or paper positions are created.</div>
          <button type="button" disabled={selected.length===0||!draft.from||!toDateReady(draft.to,latestSession)} onClick={run} className="btn btn-pri col-span-2 justify-center"><Play size={14}/> Run {selected.length} {selected.length===1?"strategy":"strategies"} in parallel</button>
        </div>
      </Panel>
    </div> : <div className="grid gap-4">
      <div className="flex flex-wrap items-center justify-between gap-2"><div><h3 className="m-0 text-base font-semibold">Batch comparison</h3><p className="m-0 mt-1 text-xs text-tx3">Each strategy has its own isolated simulation and result.</p></div><button type="button" className="btn" onClick={()=>setTab("overview")}>Edit batch</button></div>
      {submitted.length===0 ? <div className="rounded-xl border border-dashed border-line2 p-8 text-center text-sm text-tx3">Configure a batch and start parallel validation to see results here.</div> : submitted.map((p,i)=> <Panel key={p.screen} title={p.screen} badge={<span className={`tag ${queries[i].isError?"tag-r":queries[i].isSuccess?"tag-g":"tag-a"}`}>{queries[i].isFetching?"Running":queries[i].isError?"Failed":queries[i].isSuccess?"Complete":"Queued"}</span>} aside={`${p.from} → ${p.to}`}>
        {queries[i].isPending ? <Loading label="Simulation running in backend"/> : queries[i].isError ? <ErrorState error={queries[i].error} onRetry={()=>void queries[i].refetch()}/> : queries[i].data ? <BacktestResult report={queries[i].data}/> : null}
      </Panel>)}
    </div>}
    {running&&<div role="status" className="fixed right-6 bottom-6 z-20 rounded-xl border border-a/30 bg-s1 px-4 py-3 text-xs shadow-xl"><span className="dot dot-live mr-2"/>Parallel validation in progress…</div>}
  </div>;
}

function toDateReady(explicit:string,latest:string|undefined){return Boolean(explicit||latest)}
function Metric({label,value,note}:{label:string;value:string;note:string}){return <div className="rounded-xl border border-line bg-s1/60 p-3"><div className="text-[10px] text-tx3">{label}</div><div className="mt-1 text-xl font-semibold num">{value}</div><div className="text-[10px] text-tx3">{note}</div></div>}
function Field({label,children}:{label:string;children:React.ReactNode}){return <label className="grid gap-1 text-[11px] text-tx3">{label}{children}</label>}
