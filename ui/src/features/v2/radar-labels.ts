/** Where a bubble's name sits relative to the bubble. */
export type LabelSide = "below" | "above" | "right" | "left";

export type LabelPoint = {
  id: string;
  /** Bubble centre and radius in pixels inside the map. */
  x: number;
  y: number;
  r: number;
  text: string;
};

type Rect = { x: number; y: number; w: number; h: number };

/** 10px label text: approximate glyph width and line height. */
const CHAR_W = 6.2;
const LINE_H = 12;
const GAP = 2;
const SIDES: LabelSide[] = ["below", "above", "right", "left"];

function labelRect(p: LabelPoint, side: LabelSide): Rect {
  const w = p.text.length * CHAR_W + 4;
  const h = LINE_H;
  switch (side) {
    case "below":
      return { x: p.x - w / 2, y: p.y + p.r + GAP, w, h };
    case "above":
      return { x: p.x - w / 2, y: p.y - p.r - GAP - h, w, h };
    case "right":
      return { x: p.x + p.r + GAP, y: p.y - h / 2, w, h };
    case "left":
      return { x: p.x - p.r - GAP - w, y: p.y - h / 2, w, h };
  }
}

const overlaps = (a: Rect, b: Rect) =>
  a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h;

const bubbleRect = (p: LabelPoint): Rect => ({ x: p.x - p.r, y: p.y - p.r, w: 2 * p.r, h: 2 * p.r });

/**
 * Greedy label placement: points earlier in the list win. Each point tries below, above, right and
 * left, and takes the first side that stays inside the map and covers no placed label and no other
 * bubble. Points with no free side get no label (the name still shows on hover).
 * `forced` ids always get a label, on the first free side or below.
 */
export function placeLabels(
  points: LabelPoint[],
  width: number,
  height: number,
  forced: ReadonlySet<string> = new Set(),
): Map<string, LabelSide> {
  const result = new Map<string, LabelSide>();
  if (width <= 0 || height <= 0) return result;
  const bubbles = points.map((p) => ({ id: p.id, rect: bubbleRect(p) }));
  const placed: Rect[] = [];
  const order = [...points.filter((p) => forced.has(p.id)), ...points.filter((p) => !forced.has(p.id))];
  for (const p of order) {
    const side = SIDES.find((s) => {
      const r = labelRect(p, s);
      if (r.x < 0 || r.y < 0 || r.x + r.w > width || r.y + r.h > height) return false;
      if (placed.some((q) => overlaps(q, r))) return false;
      return !bubbles.some((b) => b.id !== p.id && overlaps(b.rect, r));
    });
    const chosen = side ?? (forced.has(p.id) ? "below" : undefined);
    if (chosen) {
      result.set(p.id, chosen);
      placed.push(labelRect(p, chosen));
    }
  }
  return result;
}
