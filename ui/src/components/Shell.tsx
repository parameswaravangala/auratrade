import { Link, Outlet, useRouterState } from "@tanstack/react-router";
import clsx from "clsx";
import { Activity, BrainCircuit, Gauge, Info, LayoutDashboard, Moon, Radar, Search, Sun } from "lucide-react";
import { useEffect, useState } from "react";
import { Toaster } from "sonner";
import { NAV } from "@/app/nav";
import { useTheme } from "@/app/theme";
import { useHealth } from "@/api/queries";
import { istTime } from "@/lib/time";
import { Aura } from "./Aura";
import { CommandPalette } from "./CommandPalette";

export function Shell() {
  const [theme, toggleTheme] = useTheme();
  const [paletteOpen, setPaletteOpen] = useState(false);
  const path = useRouterState({ select: (s) => s.location.pathname });
  const current = NAV.find((n) => n.to === path) ?? (path === "/about" ? null : NAV[0]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "k") {
        e.preventDefault();
        setPaletteOpen((o) => !o);
      }
    };
    addEventListener("keydown", onKey);
    return () => {
      removeEventListener("keydown", onKey);
    };
  }, []);

  if (path === "/" || path === "/v2" || path.startsWith("/v2/")) return <V2Shell theme={theme} toggleTheme={toggleTheme} />;

  return (
    <>
      <Aura />
      <div className="relative z-[1] grid h-full grid-cols-[72px_minmax(0,1fr)] grid-rows-[56px_1fr]">
        <nav
          aria-label="Main"
          className="row-span-2 flex flex-col items-center gap-2 border-r border-line bg-s1 py-3.5 backdrop-blur-xl"
        >
          <Mark />
          {NAV.map((n) => (
            <Link
              key={n.to}
              to={n.to}
              title={n.live ? n.label : `${n.label} (designed, not built yet)`}
              aria-label={n.label}
              className="group relative grid size-11 place-items-center rounded-xl text-tx3 transition hover:bg-s2 hover:text-tx"
              activeOptions={{ exact: true, includeSearch: false }}
              activeProps={{
                className:
                  "!text-a bg-a/10 shadow-[0_0_0_1px_color-mix(in_srgb,var(--a)_35%,transparent),0_0_20px_color-mix(in_srgb,var(--a)_18%,transparent)]",
              }}
            >
              <n.icon size={18} strokeWidth={1.7} />
              {!n.live && <span className="absolute right-1.5 bottom-1.5 size-1.5 rounded-full bg-tx3" />}
            </Link>
          ))}
          <div className="flex-1" />
          <Link
            to="/about"
            aria-label="About and notices"
            className="grid size-11 place-items-center rounded-xl text-tx3 hover:bg-s2 hover:text-tx"
          >
            <Info size={18} strokeWidth={1.7} />
          </Link>
          <button
            type="button"
            onClick={toggleTheme}
            aria-label={theme === "dark" ? "Switch to light theme" : "Switch to dark theme"}
            className="grid size-11 cursor-pointer place-items-center rounded-xl text-tx3 hover:bg-s2 hover:text-tx"
          >
            {theme === "dark" ? <Moon size={18} strokeWidth={1.7} /> : <Sun size={18} strokeWidth={1.7} />}
          </button>
        </nav>

        <header className="flex items-center gap-3.5 border-b border-line bg-s1 px-5 backdrop-blur-xl">
          <h1 className="m-0 min-w-0 truncate text-[15px] font-semibold whitespace-nowrap">
            {current?.label ?? "About"}
            <small className="ml-1.5 font-medium text-tx3">
              {current?.subtitle ?? "licences and notices"}
            </small>
          </h1>
          <button
            type="button"
            onClick={() => {
              setPaletteOpen(true);
            }}
            className="ml-2 flex h-[34px] w-[min(400px,40vw)] shrink-0 cursor-pointer items-center gap-2 rounded-[10px] border border-line bg-s2 px-3 text-tx3"
          >
            <Search size={16} />
            <span className="truncate">Jump to, run, resolve…</span>
            <kbd className="num ml-auto rounded-[5px] border border-line2 px-1.5 text-[11px]">Ctrl K</kbd>
          </button>
          <div className="ml-auto flex items-center gap-2.5">
            <span className="pill pill-paper">Paper · Dev</span>
            <BackendPill />
            <Clock />
          </div>
        </header>

        <main className="relative overflow-auto px-5 pt-[18px] pb-6">
          <Outlet />
        </main>
      </div>
      <CommandPalette open={paletteOpen} onOpenChange={setPaletteOpen} />
      <Toaster theme={theme} position="bottom-right" toastOptions={{ className: "glass" }} />
    </>
  );
}

function Mark() {
  return (
    <div className="relative mb-4 size-[38px]" aria-hidden>
      <div className="spin absolute inset-0 rounded-full border-2 border-transparent border-t-a border-r-b" />
      <div
        className="spin absolute inset-[7px] rounded-full border-2 border-transparent border-t-c border-l-a"
        style={{ animationDirection: "reverse", animationDuration: "4s" }}
      />
      <div className="absolute inset-[15px] rounded-full bg-a shadow-[0_0_14px_var(--a)]" />
    </div>
  );
}

function BackendPill() {
  const h = useHealth();
  const up = h.data?.status === "UP";
  const label = h.isPending ? "Backend…" : up ? "Backend" : "Backend down";
  return (
    <span
      className="pill"
      title={
        up ? "Spring Boot is up" : "Start the backend: SPRING_PROFILES_ACTIVE=dev ./mvnw spring-boot:run"
      }
    >
      <span className={clsx("dot", up ? "dot-live" : h.isPending ? "bg-tx3" : "bg-dn")} />
      {label}
    </span>
  );
}

function Clock() {
  const [now, setNow] = useState(() => new Date());
  useEffect(() => {
    const id = setInterval(() => {
      setNow(new Date());
    }, 1000);
    return () => {
      clearInterval(id);
    };
  }, []);
  return <span className="num text-xs text-tx2">{istTime(now)} IST</span>;
}

function V2Shell({theme,toggleTheme}:{theme:"dark"|"light";toggleTheme:()=>void}) {
  const links = [
    {to:"/v2/dashboard",label:"Dashboard",icon:LayoutDashboard},
    {to:"/v2/intelligence-center",label:"Intelligence Center",icon:BrainCircuit},
    {to:"/v2/opportunities",label:"Opportunity Radar",icon:Radar},
  ] as const;
  const path = useRouterState({select:(s)=>s.location.pathname});
  return <>
    <div style={{minHeight:"100vh",display:"grid",gridTemplateColumns:"230px minmax(0,1fr)",background:"#07111f",color:"#e7f0ff"}}>
      <aside style={{borderRight:"1px solid rgba(130,160,190,.2)",padding:"22px 14px",background:"#091625",display:"flex",flexDirection:"column",gap:8}}>
        <Link to="/v2/dashboard" style={{display:"flex",alignItems:"center",gap:11,padding:"8px 10px 22px",color:"#e7f0ff",textDecoration:"none"}}>
          <span style={{width:34,height:34,borderRadius:11,display:"grid",placeItems:"center",background:"linear-gradient(135deg,#31d8c3,#2879b9)",fontWeight:900,color:"#03121d"}}>A</span>
          <span><b style={{display:"block",letterSpacing:".04em"}}>AuraTrade</b><small style={{color:"#7f99b5",fontSize:9,letterSpacing:".16em"}}>INTELLIGENCE V2</small></span>
        </Link>
        <small style={{color:"#69839f",padding:"8px 10px",letterSpacing:".14em"}}>WORKSPACE</small>
        {links.map(({to,label,icon:Icon})=><Link key={to} to={to} style={{display:"flex",alignItems:"center",gap:12,padding:"12px 11px",borderRadius:10,textDecoration:"none",fontSize:13,fontWeight:650,color:path===to?"#79e5d2":"#a3b5ca",background:path===to?"rgba(48,208,185,.12)":"transparent",border:path===to?"1px solid rgba(48,208,185,.24)":"1px solid transparent"}}><Icon size={17}/>{label}</Link>)}
        <div style={{marginTop:"auto",padding:"12px 10px",fontSize:11,color:"#7189a3",lineHeight:1.6}}>V2 navigation is isolated from legacy screens. Modules appear here as they are migrated.</div>
      </aside>
      <div style={{minWidth:0,display:"flex",flexDirection:"column"}}>
        <header style={{height:58,display:"flex",alignItems:"center",justifyContent:"space-between",padding:"0 24px",borderBottom:"1px solid rgba(130,160,190,.2)",background:"#091625"}}>
          <span style={{fontSize:12,color:"#90a5be"}}>AuraTrade <span style={{color:"#5ddac7"}}>/</span> V2 workspace</span>
          <div style={{display:"flex",alignItems:"center",gap:14,fontSize:12,color:"#8fa4be"}}><span>● Backend status is shown on each screen</span><button type="button" onClick={toggleTheme} aria-label="Toggle theme" style={{background:"transparent",border:0,color:"inherit",cursor:"pointer"}}>{theme==="dark"?<Moon size={17}/>:<Sun size={17}/>}</button></div>
        </header>
        <main style={{minWidth:0,minHeight:0,flex:1,overflow:"auto"}}><Outlet/></main>
      </div>
    </div>
    <Toaster theme={theme} position="bottom-right" toastOptions={{className:"glass"}}/>
  </>;
}
