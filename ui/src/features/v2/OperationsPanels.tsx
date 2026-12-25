import { createContext, useContext, useEffect, useState, type ReactNode } from "react";
import {
  ArrowDown,
  ArrowUp,
  ChevronDown,
  ChevronRight,
  EyeOff,
  Maximize2,
  Minimize2,
  SlidersHorizontal,
} from "lucide-react";
import { AREAS, mayLeave, type Area } from "./operations-areas";
import { arranged, useAreaLayout } from "./operations-layout";

export type OpsPanel = {
  id: string;
  title: string;
  /** What the panel is for, in one plain line. */
  about: string;
  /** A short fact beside the title, still shown when the panel is closed. */
  meta?: string;
  /** Half the width unless the owner widens it. */
  half?: boolean;
  /** Starts closed. A closed panel asks the server for nothing. */
  closed?: boolean;
  body: ReactNode;
};

const Show = createContext<(id: string) => void>(() => undefined);
/** Opens another panel of the same area and brings it into view. */
// eslint-disable-next-line react-refresh/only-export-components -- the hook belongs to this frame
export const useShowPanel = () => useContext(Show);

const domId = (id: string) => `ops-panel-${id}`;
const bring = (id: string) => {
  const panel = document.getElementById(domId(id));
  if (typeof panel?.scrollIntoView === "function") panel.scrollIntoView({ block: "start" });
};

const SETTLE_MS = 6000;
const HANDS = ["wheel", "touchstart", "pointerdown", "keydown"] as const;
/** Keeps a panel in view while the ones above it still load and grow, until the reader moves. */
function keepInView(id: string) {
  bring(id);
  const grid = document.getElementById(domId(id))?.parentElement;
  if (!grid || typeof ResizeObserver === "undefined") return;
  const watch = new ResizeObserver(() => {
    bring(id);
  });
  const stop = () => {
    watch.disconnect();
    clearTimeout(timer);
    for (const hand of HANDS) window.removeEventListener(hand, stop);
  };
  const timer = setTimeout(stop, SETTLE_MS);
  for (const hand of HANDS) window.addEventListener(hand, stop, { passive: true });
  watch.observe(grid);
  return stop;
}

/** One area: its panels, each of which can be opened, hidden, moved and widened. */
export function OperationsPanels({
  area,
  focus,
  panels,
}: {
  area: Area;
  focus?: string;
  panels: OpsPanel[];
}) {
  const { layout, save, reset } = useAreaLayout(area);
  const [customise, setCustomise] = useState(false);
  // A panel asked for by a link is shown whatever the saved layout says, until it is closed here.
  const [asked, setAsked] = useState(focus);
  useEffect(() => {
    if (asked) return keepInView(asked);
  }, [asked]);

  const order = arranged(
    panels.map((p) => p.id),
    layout.order,
  );
  const hidden = (id: string) => id !== asked && layout.hidden.includes(id);
  const open = (p: OpsPanel) => p.id === asked || (layout.open[p.id] ?? !p.closed);
  const wide = (p: OpsPanel) => layout.wide[p.id] ?? !p.half;
  const shown = order.filter((id) => !hidden(id));
  const element = (id: string) => document.getElementById(domId(id));

  const setOpen = (ids: string[], value: boolean) => {
    if (!value && !ids.every((id) => mayLeave(element(id)))) return;
    if (asked && ids.includes(asked)) setAsked(undefined);
    save({ ...layout, open: { ...layout.open, ...Object.fromEntries(ids.map((id) => [id, value])) } });
  };
  const setHidden = (id: string, value: boolean) => {
    if (value && !mayLeave(element(id))) return;
    if (id === asked) setAsked(undefined);
    save({ ...layout, hidden: [...layout.hidden.filter((h) => h !== id), ...(value ? [id] : [])] });
  };
  const move = (id: string, by: 1 | -1) => {
    const other = shown[shown.indexOf(id) + by];
    if (!other) return;
    save({ ...layout, order: order.map((x) => (x === id ? other : x === other ? id : x)) });
  };

  return (
    <Show.Provider
      value={(id) => {
        setAsked(id);
        bring(id);
      }}
    >
      <header className="ops-area-head">
        <div>
          <h2>{AREAS[area].label}</h2>
          <p>{AREAS[area].about}</p>
        </div>
        <button
          type="button"
          className="ops-btn"
          aria-expanded={customise}
          onClick={() => {
            setCustomise(!customise);
          }}
        >
          <SlidersHorizontal size={15} aria-hidden /> Customise
        </button>
      </header>
      {customise && (
        <section className="ops-customise" aria-label="Customise this area">
          <p>Choose what to see here. This browser remembers it.</p>
          <div className="ops-choices">
            {order.map((id) => {
              const p = panels.find((x) => x.id === id);
              return (
                <label key={id}>
                  <input
                    type="checkbox"
                    role="switch"
                    className="ops-toggle"
                    checked={!hidden(id)}
                    onChange={(e) => {
                      setHidden(id, !e.target.checked);
                    }}
                  />
                  {p?.title}
                </label>
              );
            })}
          </div>
          <div className="ops-row">
            <button
              type="button"
              className="ops-btn"
              onClick={() => {
                setOpen(order, true);
              }}
            >
              Open all
            </button>
            <button
              type="button"
              className="ops-btn"
              onClick={() => {
                setOpen(order, false);
              }}
            >
              Close all
            </button>
            <button
              type="button"
              className="ops-btn"
              onClick={() => {
                if (!order.every((id) => mayLeave(element(id)))) return;
                setAsked(undefined);
                reset();
              }}
            >
              Reset layout
            </button>
          </div>
        </section>
      )}
      {shown.length === 0 && (
        <p className="ops-empty">Every panel here is hidden. Use Customise to show them again.</p>
      )}
      <div className="ops-grid">
        {shown.map((id, i) => {
          const p = panels.find((x) => x.id === id);
          if (!p) return null;
          const isOpen = open(p);
          const isWide = wide(p);
          return (
            <section
              key={id}
              id={domId(id)}
              className={`ops-panel ${isWide ? "ops-wide" : ""} ${isOpen ? "" : "ops-closed"}`}
              aria-label={p.title}
            >
              <header>
                <button
                  type="button"
                  className="ops-title"
                  aria-expanded={isOpen}
                  aria-label={`${isOpen ? "Close" : "Open"} ${p.title}`}
                  onClick={() => {
                    setOpen([id], !isOpen);
                  }}
                >
                  {isOpen ? <ChevronDown size={17} aria-hidden /> : <ChevronRight size={17} aria-hidden />}
                  <span>
                    <strong>{p.title}</strong>
                    <small>{p.about}</small>
                  </span>
                </button>
                {p.meta && <span className="ops-meta">{p.meta}</span>}
                <div className="ops-tools" role="group" aria-label={`Arrange ${p.title}`}>
                  <button
                    type="button"
                    title="Move up"
                    aria-label={`Move ${p.title} up`}
                    disabled={i === 0}
                    onClick={() => {
                      move(id, -1);
                    }}
                  >
                    <ArrowUp size={15} />
                  </button>
                  <button
                    type="button"
                    title="Move down"
                    aria-label={`Move ${p.title} down`}
                    disabled={i === shown.length - 1}
                    onClick={() => {
                      move(id, 1);
                    }}
                  >
                    <ArrowDown size={15} />
                  </button>
                  <button
                    type="button"
                    className="ops-width"
                    title={isWide ? "Half width" : "Full width"}
                    aria-label={`Make ${p.title} ${isWide ? "narrow" : "wide"}`}
                    onClick={() => {
                      save({ ...layout, wide: { ...layout.wide, [id]: !isWide } });
                    }}
                  >
                    {isWide ? <Minimize2 size={15} /> : <Maximize2 size={15} />}
                  </button>
                  <button
                    type="button"
                    title="Hide"
                    aria-label={`Hide ${p.title}`}
                    onClick={() => {
                      setHidden(id, true);
                    }}
                  >
                    <EyeOff size={15} />
                  </button>
                </div>
              </header>
              {isOpen && <div className="ops-body">{p.body}</div>}
            </section>
          );
        })}
      </div>
    </Show.Provider>
  );
}
