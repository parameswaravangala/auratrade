import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { z } from "zod";
import { getJson } from "@/api/client";

/** Owner-only administration of the Operations Center (ADR 0090). */
const RESETS = "/api/v1/owner/portfolio-resets";
const MARKET = "/api/v1/owner/market-data";
const TRACK_B = "/api/v1/owner/omega-link/track-b";

const int = z.number().int();
const text = z.string();
const day = z.iso.date();

export const ResetPreview = z.object({
  scope: text,
  accountIds: z.array(int),
  accounts: z.array(
    z.object({
      accountId: int,
      name: text,
      status: text,
      startingCapital: z.number(),
      cash: z.number(),
      startedOn: day,
      restartsOn: day.nullable(),
      autonomyOn: z.boolean(),
      openDecisions: int,
      counts: z.record(text, int),
      excluded: text.nullable(),
    }),
  ),
  digest: text,
  confirmation: text,
  backupDirectory: text,
  blockers: z.array(text),
});
export type ResetPreview = z.infer<typeof ResetPreview>;

export const ResetOperation = z.object({
  id: int,
  scope: text,
  accountIds: z.array(int),
  reason: text,
  requestedBy: text,
  status: text,
  phase: text,
  detail: text.nullable(),
  backupFile: text.nullable(),
  backupSha256: text.nullable(),
  resetAt: text.nullable(),
  reconciliation: z.record(text, z.unknown()).nullable(),
  createdAt: text,
  updatedAt: text,
  actions: z.array(z.enum(["resume", "retry", "restore", "release"])),
});
export type ResetOperation = z.infer<typeof ResetOperation>;
export type ResetAction = ResetOperation["actions"][number];

const Range = z.object({ from: day, to: day, sessions: int });
export const BackfillPlan = z.object({
  coverage: z.object({
    provider: text,
    barsPerSession: int.nullable(),
    totals: z.object({
      instruments: int,
      sessions: int,
      expected: int,
      stored: int,
      missing: int,
      leading: int,
      unrecovered: int,
      partial: int,
      instrumentsWithGaps: int,
    }),
    days: z.array(
      z.object({
        date: day,
        special: z.boolean(),
        expected: int,
        stored: int,
        missing: int,
        unrecovered: int,
      }),
    ),
    shares: z.array(
      z.object({
        instrumentId: int,
        symbol: text,
        stored: int,
        missing: int,
        leading: int,
        unrecovered: int,
        partial: int,
        firstStored: day.nullable(),
        missingRanges: z.array(Range),
      }),
    ),
    sharesTruncated: z.boolean(),
    notes: z.array(text),
  }),
  requests: z.array(z.object({ from: day, to: day, instruments: int, sessions: int })),
  providerCalls: int,
  estimatedNights: int,
  limits: z.object({
    callsPerMinute: int,
    callsPer30Minutes: int,
    bulkSharePercent: int,
    hours: text,
  }),
  digest: text,
  blockers: z.array(text),
  warnings: z.array(text),
});
export type BackfillPlan = z.infer<typeof BackfillPlan>;

export const BackfillRequest = z.object({
  id: int,
  source: text,
  interval: text,
  from: day,
  to: day,
  status: text,
  pending: int,
  done: int,
  failed: int,
  candlesStored: int,
  firstFailures: z.array(text),
});
export type BackfillRequest = z.infer<typeof BackfillRequest>;

const Reconciliation = z.object({
  requestId: int,
  mode: text,
  status: text,
  requestedBy: text.nullable(),
  wanted: int,
  nowStored: int,
  unrecovered: int,
  outstanding: int,
  errors: z.array(text),
});

const CalendarEntry = z.object({
  day,
  kind: z.enum(["HOLIDAY", "SPECIAL"]),
  name: text,
  opens: text.nullable(),
  closes: text.nullable(),
});
export type CalendarEntry = z.infer<typeof CalendarEntry>;

export const CalendarPreview = z.object({
  year: int,
  nextVersion: int,
  unchanged: z.boolean(),
  documentSha256: text.nullable(),
  tradingDaysBefore: int,
  tradingDaysAfter: int,
  changes: z.array(z.object({ day, change: text, before: text.nullable(), after: text.nullable() })),
  errors: z.array(text),
  warnings: z.array(text),
  digest: text.nullable(),
});
export type CalendarPreview = z.infer<typeof CalendarPreview>;

export const CalendarVersion = z.object({
  id: int,
  year: int,
  version: int,
  circularId: text,
  circularDate: day,
  sourceUrl: text,
  documentName: text,
  documentSha256: text,
  note: text,
  importedBy: text,
  importedAt: text,
  entries: z.array(CalendarEntry),
});
export type CalendarVersion = z.infer<typeof CalendarVersion>;

const Activation = z.object({
  accountId: int,
  account: text,
  active: z.boolean(),
  note: text,
  by: text,
  at: text,
});
export const NewsWatch = z.object({
  session: day,
  madeAt: text,
  frozenAt: text.nullable(),
  stories: int,
  items: z.array(
    z.object({
      headline: text,
      link: text.nullable(),
      at: text,
      tone: text,
      sources: text,
      shares: z.array(z.object({ symbol: text, reason: text, move: z.number().nullable() })),
    }),
  ),
});
export const NewsPicks = z.object({
  session: day,
  madeAt: text,
  receivedAt: text,
  provenInTime: z.boolean(),
  picks: z.array(
    z.object({
      symbol: text,
      rank: int,
      headline: text.nullable(),
      source: text.nullable(),
      reason: text.nullable(),
    }),
  ),
});
export const LiveList = z.object({
  session: day,
  madeAt: text,
  receivedAt: text,
  picks: z.array(
    z.object({
      symbol: text,
      rank: int,
      headline: text.nullable(),
      source: text.nullable(),
      reason: text.nullable(),
      addedAt: text,
      morning: z.boolean(),
      movedBefore: z.number().nullable(),
    }),
  ),
  dropped: z.array(z.object({ symbol: text, reason: text })),
  left: z.array(z.object({ symbol: text, reason: text })).default([]),
});
const Reviewed = z.object({
  symbol: text,
  change: z.number(),
  headline: text.nullable(),
  why: text.nullable(),
});
/** OMEGA's own review of its list of one session. `result` is after costs, `market` before. */
export const SelfReview = z.object({
  session: day,
  madeAt: text,
  receivedAt: text,
  using: text,
  result: z.number().nullable(),
  market: z.number(),
  picks: z.array(Reviewed),
  missed: z.array(Reviewed),
  sessions: int,
  nextLook: int,
  tried: z.array(z.object({ rule: text, result: z.number().nullable(), lead: z.number().nullable() })),
  change: z.object({ day, rule: text, why: text }).nullable(),
});
export const LiveNews = z.object({
  asOf: text,
  receivedAt: text.nullable(),
  stories: z.array(
    z.object({
      id: text,
      headline: text,
      link: text.nullable(),
      at: text,
      sources: text,
      world: z.boolean(),
      receivedAt: text.nullable(),
      shownAt: text.nullable(),
      publishers: int,
      shares: z.array(
        z.object({
          symbol: text,
          reason: text,
          held: z.boolean(),
          listed: z.boolean(),
          effect: z.enum(["good", "bad", "unclear"]),
          grave: z.boolean(),
          action: z.enum(["BUY", "WATCH", "AVOID", "ADD", "HOLD", "REDUCE", "EXIT", "REVIEW"]),
          advice: text,
        }),
      ),
    }),
  ),
});
export type LiveStory = z.infer<typeof LiveNews>["stories"][number];
export const TrackBView = z.object({
  activation: Activation.nullable(),
  news: NewsWatch.nullish(),
  newsPicks: z.array(NewsPicks).nullish(),
  liveList: LiveList.nullish(),
  reviews: z.array(SelfReview).default([]),
  forecasts: z.array(
    z.object({
      session: day,
      status: text,
      reason: text,
      receivedAt: text,
      provenInTime: z.boolean(),
      model: text,
      picks: z.array(text),
      outcomeStatus: text.nullable(),
      hits: int.nullable(),
      ndcg: z.number().nullable(),
      top: z.array(text),
    }),
  ),
});

export type ResetScope = { all: boolean; accountIds: number[] };
export type BackfillScope = {
  interval: "DAY" | "MINUTE_1";
  from: string;
  to: string;
  series: string[];
  symbols: string[];
  includeLeading: boolean;
  retryUnrecovered: boolean;
  includePartial: boolean;
};
export type CalendarDraft = {
  year: number;
  segment: "CM";
  timezone: "Asia/Kolkata";
  sourceUrl: string;
  circularId: string;
  circularDate: string;
  documentName: string;
  document: string;
  note: string;
  entries: CalendarEntry[];
};

const post = <S extends z.ZodType>(path: string, schema: S, body: unknown = {}) =>
  getJson(path, schema, { method: "POST", body: JSON.stringify(body), contentType: "application/json" });

const adminKey = ["administration"] as const;

/** Every call here is checked again on the server; `gcTime: 0` keeps no password in memory. */
function useAdminMutation<V, S extends z.ZodType>(call: (v: V) => Promise<z.output<S>>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: call,
    retry: false,
    gcTime: 0,
    onSettled: async () => {
      await qc.invalidateQueries({ queryKey: adminKey });
    },
  });
}

export const useResetPreview = () =>
  useMutation({
    mutationFn: (s: ResetScope) => post(`${RESETS}/preview`, ResetPreview, s),
    retry: false,
  });

export const useStartReset = () =>
  useAdminMutation<
    ResetScope & {
      requestId: string;
      digest: string;
      confirmation: string;
      reason: string;
      password: string;
    },
    typeof ResetOperation
  >((v) => post(RESETS, ResetOperation, v));

export const useResetAction = () =>
  useAdminMutation<{ id: number; action: ResetAction; password?: string }, typeof ResetOperation>((v) =>
    post(
      `${RESETS}/${String(v.id)}/${v.action}`,
      ResetOperation,
      v.action === "restore" ? { password: v.password } : {},
    ),
  );

export const useResetOperations = () =>
  useQuery({
    queryKey: [...adminKey, "resets"],
    queryFn: ({ signal }) => getJson(RESETS, z.array(ResetOperation), { signal }),
    refetchInterval: (q) => (q.state.data?.some((o) => o.status === "RUNNING") ? 2_000 : 30_000),
    retry: false,
  });

export const useBackfillPlan = () =>
  useMutation({
    mutationFn: (s: BackfillScope) => post(`${MARKET}/backfills/preview`, BackfillPlan, s),
    retry: false,
  });

export const useStartBackfill = () =>
  useAdminMutation<{ scope: BackfillScope; digest: string }, z.ZodArray<typeof BackfillRequest>>((v) =>
    post(`${MARKET}/backfills`, z.array(BackfillRequest), v),
  );

export const useBackfillAction = () =>
  useAdminMutation<{ id: number; action: "cancel" | "retry" }, z.ZodUnknown>((v) =>
    post(`${MARKET}/backfills/${String(v.id)}/${v.action}`, z.unknown()),
  );

export const useBackfillRequests = () =>
  useQuery({
    queryKey: [...adminKey, "backfills"],
    queryFn: ({ signal }) => getJson(`${MARKET}/backfills`, z.array(BackfillRequest), { signal }),
    refetchInterval: (q) => (q.state.data?.some((b) => b.pending > 0) ? 10_000 : 30_000),
    retry: false,
  });

export const useReconciliation = (id: number | null) =>
  useQuery({
    queryKey: [...adminKey, "backfills", id],
    queryFn: ({ signal }) =>
      getJson(`${MARKET}/backfills/${String(id)}/reconciliation`, Reconciliation, { signal }),
    enabled: id !== null,
    refetchInterval: (q) => ((q.state.data?.outstanding ?? 0) > 0 ? 10_000 : 30_000),
    retry: false,
  });

export const useCalendarVersions = () =>
  useQuery({
    queryKey: [...adminKey, "calendar"],
    queryFn: ({ signal }) => getJson(`${MARKET}/calendar/versions`, z.array(CalendarVersion), { signal }),
    refetchInterval: 30_000,
    retry: false,
  });

export const useCalendarPreview = () =>
  useMutation({
    mutationFn: (d: CalendarDraft) => post(`${MARKET}/calendar/preview`, CalendarPreview, d),
    retry: false,
  });

export const useImportCalendar = () =>
  useAdminMutation<{ draft: CalendarDraft; digest: string; attested: boolean }, typeof CalendarVersion>((v) =>
    post(`${MARKET}/calendar/versions`, CalendarVersion, v),
  );

export const useTrackB = () =>
  useQuery({
    queryKey: [...adminKey, "track-b"],
    queryFn: ({ signal }) => getJson(TRACK_B, TrackBView, { signal }),
    refetchInterval: 30_000,
    retry: false,
  });

/** Tells the server which stories are on the screen; it keeps the first time of each. */
export const sendNewsShown = (ids: string[]) =>
  post("/api/v1/owner/omega-link/live-news/shown", z.object({ added: int }), { ids });
export const useLiveNews = (enabled: boolean) =>
  useQuery({
    queryKey: ["omega", "live-news"],
    queryFn: ({ signal }) => getJson("/api/v1/owner/omega-link/live-news", LiveNews, { signal }),
    enabled,
    refetchInterval: 30_000,
    retry: false,
  });

export const useSetTrackB = () =>
  useAdminMutation<{ accountId: number; active: boolean; note: string }, typeof Activation>((v) =>
    post(TRACK_B, Activation, v),
  );

/** One session per line: `2027-01-26, HOLIDAY, Republic Day` or `date, SPECIAL, name, 18:00, 19:00`. */
export function parseEntries(source: string): { entries: CalendarEntry[]; problems: string[] } {
  const entries: CalendarEntry[] = [];
  const problems: string[] = [];
  source.split(/\r?\n/).forEach((line, i) => {
    if (!line.trim()) return;
    const [date, kind, name, opens, closes, ...rest] = line.split(",").map((s) => s.trim());
    const parsed = CalendarEntry.safeParse({
      day: date,
      kind: kind?.toUpperCase(),
      name,
      opens: opens ?? null,
      closes: closes ?? null,
    });
    if (parsed.success && rest.length === 0 && parsed.data.name) entries.push(parsed.data);
    else problems.push(`Line ${String(i + 1)} is not "date, HOLIDAY or SPECIAL, name[, opens, closes]".`);
  });
  return { entries, problems };
}

export const formatEntries = (entries: CalendarEntry[]) =>
  entries
    .map((e) =>
      [e.day, e.kind, e.name.replaceAll(",", " "), ...(e.opens && e.closes ? [e.opens, e.closes] : [])].join(
        ", ",
      ),
    )
    .join("\n");
