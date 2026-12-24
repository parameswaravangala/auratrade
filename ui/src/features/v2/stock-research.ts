import { useQuery } from "@tanstack/react-query";
import { z } from "zod";
import { getJson } from "@/api/client";

/** What the tabs of the stock page read: `/api/v1/market/stocks/{symbol}/…` and, for the owner, Omega's view. */
const Point = z.object({ period: z.string().nullable(), value: z.number().nullable() });
const Figures = z.object({ category: z.string().nullable(), points: z.array(Point) });
const Company = z.object({
  readAt: z.string(),
  about: z.string().nullable(),
  sector: z.string().nullable(),
  marketCapCrore: z.number().nullable(),
  ratios: z.array(
    z.object({ name: z.string().nullable(), company: z.string().nullable(), sector: z.string().nullable() }),
  ),
  statementType: z.string().nullable(),
  income: z.array(Figures),
  balance: z.array(
    z.object({
      period: z.string().nullable(),
      assets: z.number().nullable(),
      liabilities: z.number().nullable(),
    }),
  ),
  cashFlow: z.array(Figures),
  holdings: z.array(Figures),
  actions: z.array(
    z.object({
      name: z.string().nullable(),
      date: z.string().nullable(),
      amount: z.number().nullable(),
      ratio: z.string().nullable(),
    }),
  ),
  missing: z.array(z.string()),
});
const Filings = z.array(
  z.object({
    at: z.string(),
    source: z.string(),
    title: z.string(),
    text: z.string().nullable(),
    link: z.string().nullable(),
  }),
);
const Peers = z.array(
  z.object({
    symbol: z.string(),
    name: z.string().nullable(),
    self: z.boolean(),
    marketCapCrore: z.number().nullable(),
    asOf: z.string().nullable(),
    close: z.number().nullable(),
    day: z.number().nullable(),
    days20: z.number().nullable(),
    days60: z.number().nullable(),
    ratios: z.record(z.string(), z.string()),
  }),
);
const Side = z.object({
  price: z.number().nullable(),
  openInterest: z.number().nullable(),
  change: z.number().nullable(),
  iv: z.number().nullable(),
});
const Options = z.object({
  readAt: z.string(),
  expiries: z.array(z.string()),
  expiry: z.string().nullable(),
  lotSize: z.number().nullable(),
  spot: z.number().nullable(),
  callOpenInterest: z.number().nullable(),
  putOpenInterest: z.number().nullable(),
  strikes: z.array(z.object({ strike: z.number(), call: Side, put: Side })),
});
const Ranks = z.array(z.object({ session: z.string(), rank: z.number(), score: z.number() }));
const Place = z.object({
  place: z.number(),
  rank: z.number(),
  headline: z.string().nullable(),
  source: z.string().nullable(),
  reason: z.string().nullable(),
});
const Omega = z.object({
  forecastSession: z.string().nullable(),
  forecast: z.number().nullable(),
  listSession: z.string().nullable(),
  morningAt: z.string().nullable(),
  morning: Place.nullable(),
  liveAt: z.string().nullable(),
  live: Place.nullable(),
  removed: z.string().nullable(),
  stories: z.array(
    z.object({
      at: z.string(),
      headline: z.string(),
      link: z.string().nullable(),
      source: z.string(),
      reason: z.string(),
      effect: z.string(),
    }),
  ),
});
export type Company = z.infer<typeof Company>;
export type Filing = z.infer<typeof Filings>[number];
export type Omega = z.infer<typeof Omega>;
export type Figures = z.infer<typeof Figures>;

function useStock<T extends z.ZodType>(symbol: string, part: string, schema: T, every: number | false) {
  return useQuery({
    queryKey: ["stock", symbol, part] as const,
    queryFn: ({ signal }) =>
      getJson(
        part === "omega"
          ? `/api/v1/owner/stocks/${encodeURIComponent(symbol)}/omega`
          : `/api/v1/market/stocks/${encodeURIComponent(symbol)}/${part}`,
        schema,
        { signal },
      ),
    refetchInterval: every,
    staleTime: 30_000,
    retry: false,
  });
}
export const useCompany = (symbol: string) => useStock(symbol, "company", Company, false);
export const useFilings = (symbol: string) => useStock(symbol, "filings", Filings, 60_000);
export const usePeers = (symbol: string) => useStock(symbol, "peers", Peers, false);
export const useRanks = (symbol: string) => useStock(symbol, "ranks", Ranks, false);
export const useOmegaView = (symbol: string) => useStock(symbol, "omega", Omega, 60_000);
export const useOptions = (symbol: string, expiry: string | null) =>
  useStock(symbol, expiry ? `options?expiry=${expiry}` : "options", Options, 60_000);

const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
const month = (period: string | null) => {
  const m = /^([A-Z][a-z]{2}) (\d{4})$/.exec(period ?? "");
  return m ? Number(m[2]) * 12 + MONTHS.indexOf(m[1] ?? "") : null;
};

/**
 * Growth since the year before, or null. The provider's history can skip years ("Mar 2026" is then followed by "Mar 2006")
 * and it still reports a change between the two, so its own percentage is never shown.
 */
export function yearly(points: Figures["points"], i: number): number | null {
  const now = points[i];
  const before = points[i + 1];
  const a = month(now?.period ?? null);
  const b = month(before?.period ?? null);
  if (a === null || b === null || a - b !== 12 || now?.value == null || !before?.value || before.value < 0) {
    return null;
  }
  return now.value / before.value - 1;
}

/** Only the newest figures without a gap of years: twenty-year-old figures say nothing about the company today. */
export function recent<T extends { period: string | null }>(points: T[], step = 12): T[] {
  const out: T[] = [];
  for (const p of points) {
    const last = out.at(-1);
    if (last) {
      const a = month(last.period);
      const b = month(p.period);
      if (a === null || b === null || a - b > step) break;
    }
    out.push(p);
  }
  return out;
}

export interface NewsRow {
  at: string;
  headline: string;
  source: string;
  link: string | null;
  effect: string | null;
}

const SAID = /^.*?\bhas informed the (?:stock )?exchanges?(?: that| about| regarding| of)?\s+/i;

/** The exchange's sentence without its opening formula and the repeated subject. */
export function filingText(f: Filing): string {
  const text = (f.text ?? "")
    .replace(/\s*\|SUBJECT:.*$/s, "")
    .replace(SAID, "")
    .trim();
  return text ? text.charAt(0).toUpperCase() + text.slice(1) : f.title;
}

const JUDGED = /^(Official order|Correction, too small)/;

/** Filings and Omega's stories, newest first; a filing that Omega also read is shown once, with its effect and what it read in it. */
export function newsRows(filings: Filing[], stories: Omega["stories"]): NewsRow[] {
  const read = new Map<string | null, Omega["stories"][number]>();
  for (const s of stories) {
    if (s.link && (!read.has(s.link) || JUDGED.test(s.headline))) read.set(s.link, s);
  }
  const judged = (link: string | null) => {
    const said = read.get(link)?.headline;
    return said && JUDGED.test(said) ? said : null;
  };
  const links = new Set(filings.map((f) => f.link));
  return [
    ...filings.map((f) => ({
      at: f.at,
      headline: judged(f.link) ?? filingText(f),
      source: f.source,
      link: f.link,
      effect: f.link ? (read.get(f.link)?.effect ?? null) : null,
    })),
    ...stories
      .filter((s) => !s.link || !links.has(s.link))
      .map((s) => ({ at: s.at, headline: s.headline, source: s.source, link: s.link, effect: s.effect })),
  ].sort((a, b) => b.at.localeCompare(a.at));
}
