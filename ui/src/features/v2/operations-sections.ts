export const sections = [
  "Overview",
  "Data sources",
  "Ingestion",
  "Jobs & audit",
  "Strategies",
  "Backtests",
  "Lineage",
  "Learning",
  "Reliability",
  "Configuration",
  "Administration",
] as const;
export type Section = (typeof sections)[number];
