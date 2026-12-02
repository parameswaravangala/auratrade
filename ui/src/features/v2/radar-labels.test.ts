import { describe, expect, it } from "vitest";
import { placeLabels, type LabelPoint } from "./radar-labels";

const point = (id: string, x: number, y: number): LabelPoint => ({ id, x, y, r: 8, text: id });

describe("placeLabels", () => {
  it("labels isolated bubbles below", () => {
    const labels = placeLabels([point("AAA", 100, 100), point("BBB", 300, 100)], 400, 300);
    expect(labels.get("AAA")).toBe("below");
    expect(labels.get("BBB")).toBe("below");
  });

  it("moves a label to a free side instead of overlapping a neighbour", () => {
    // BBB sits right under AAA, so AAA's label cannot go below; above is free.
    const labels = placeLabels([point("AAA", 100, 100), point("BBB", 100, 122)], 400, 300);
    expect(labels.get("AAA")).toBe("above");
    expect(labels.has("BBB")).toBe(true);
  });

  it("drops a label that has no free side, but always labels a forced bubble", () => {
    // MID is boxed in by bubbles on all four sides, and the neighbours are placed first.
    const ring = [point("UP", 100, 78), point("DN", 100, 122), point("LT", 60, 100), point("RT", 140, 100)];
    expect(placeLabels([...ring, point("MID", 100, 100)], 300, 300).has("MID")).toBe(false);
    expect(placeLabels([...ring, point("MID", 100, 100)], 300, 300, new Set(["MID"])).has("MID")).toBe(true);
  });

  it("keeps labels inside the map and places none before it is measured", () => {
    expect(placeLabels([point("EDGE", 2, 2)], 0, 0).size).toBe(0);
    const labels = placeLabels([point("EDGE", 395, 150)], 400, 300);
    expect(labels.get("EDGE")).toBe("left");
  });
});
