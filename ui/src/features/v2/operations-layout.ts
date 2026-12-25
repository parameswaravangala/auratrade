import { useState } from "react";
import { z } from "zod";

const KEY = "auratrade.operations.layout";
const AreaLayout = z.object({
  order: z.array(z.string()).default([]),
  hidden: z.array(z.string()).default([]),
  open: z.record(z.string(), z.boolean()).default({}),
  wide: z.record(z.string(), z.boolean()).default({}),
});
export type AreaLayout = z.infer<typeof AreaLayout>;
const Stored = z.record(z.string(), AreaLayout);
const EMPTY: AreaLayout = { order: [], hidden: [], open: {}, wide: {} };

function read(): Record<string, AreaLayout> {
  try {
    return Stored.parse(JSON.parse(localStorage.getItem(KEY) ?? "{}"));
  } catch {
    return {}; // blocked storage or an older format: the normal layout
  }
}

/** One area's own arrangement. A per-browser convenience, so storage failures are ignored. */
export function useAreaLayout(area: string) {
  const [layout, setLayout] = useState<AreaLayout>(() => read()[area] ?? EMPTY);
  const save = (next: AreaLayout) => {
    setLayout(next);
    try {
      localStorage.setItem(KEY, JSON.stringify({ ...read(), [area]: next }));
    } catch {
      /* private mode: keep the in-memory choice */
    }
  };
  return {
    layout,
    save,
    reset: () => {
      save(EMPTY);
    },
  };
}

/** The panels' ids in the chosen order; a panel added later comes after the arranged ones. */
export function arranged(ids: string[], order: string[]): string[] {
  const known = order.filter((id) => ids.includes(id));
  return [...known, ...ids.filter((id) => !known.includes(id))];
}
