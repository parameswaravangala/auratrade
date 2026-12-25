/** The seven areas of the Operations Center (ADR 0094). Every fact and control has one home. */
export const AREAS = {
  home: { label: "Home", about: "Is everything working, and what needs you" },
  jobs: { label: "Jobs", about: "What runs by itself, with a switch for each" },
  data: { label: "Data", about: "Sources, prices, missing data and the calendar" },
  news: { label: "News checks", about: "News waiting for review, and how it travels" },
  strategies: { label: "Strategies", about: "Strategy health, backtests and learning" },
  system: { label: "System", about: "Services, memory and speed" },
  settings: { label: "Settings", about: "Limits, defaults and their history" },
} as const;
export type Area = keyof typeof AREAS;
export const AREA_IDS = Object.keys(AREAS) as [Area, ...Area[]];

/** Asks before unpublished settings are lost. True when it is fine to go on. */
export function mayLeave(root: ParentNode | null): boolean {
  const draft = root?.querySelector('form[data-config-draft="true"]');
  if (!draft) return true;
  return (
    draft.getAttribute("aria-busy") !== "true" &&
    window.confirm("You have changes that are not saved. Leave without saving them?")
  );
}
