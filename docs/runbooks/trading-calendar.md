# Runbook: NSE trading calendar

The trading calendar decides which days NSE equities trade. It fails closed: a year with no
`COVERS` row makes every market-data check throw `CalendarNotCoveredException` (ADR 0012).

- File: `src/main/resources/calendar/nse-calendar.csv` (packaged in the jar).
- Loaded once at startup. Changes take effect only after a restart.
- Override: set `auratrade.marketdata.calendar-file` to another location, for example
  `file:/opt/auratrade/nse-calendar.csv`. Any Spring resource URL works.
- Alerts: logger `com.auratrade.marketdata.CalendarAlerts`, checked at startup. It warns if the
  current year is not covered and, from 1 December, if the next year is not covered.

## Source

Only the official NSE list: the "Holidays" page under Resources, Exchange Communications, product
"Equities", tab "Trading Holidays" (www.nseindia.com, which redirects to www.nseindia.in as of
2026-11-26), or the NSE circular for the year. Never fill it from memory, a blog or an AI assistant
without checking each row against that page.

## Add a new year (every December)

1. Open the official page for the new year, product "Equities", tab "Trading Holidays".
2. On a branch, add a comment block with the source URL and the date you read it, then:
   - one `HOLIDAY,yyyy-mm-dd,description` row per weekday holiday;
   - one `SPECIAL,yyyy-mm-dd,description` row per session on a normally closed day (for example
     Muhurat trading on a weekend);
   - holidays on Saturday or Sunday need no row.
3. Add `COVERS,yyyy` last, only when every row is in. A partly filled year is worse than none.
4. Check each date's weekday against the page, run `./mvnw verify`, open a PR, deploy.
5. Confirm the startup log no longer shows a `CalendarAlerts` warning for that year.

## Verify a past year against NSE's archive

Annual lists miss later changes: election holidays, declared public holidays, and special live
sessions on Saturdays or Sundays (disaster-recovery drills, Budget day). In 2024 alone there were
five. NSE publishes a Capital Market bhavcopy for every day it trades, so the archive is official
evidence of what actually happened (available from 2024-01-01).

1. In Git Bash: `scripts/calendar/probe-nse-trading-days.sh 2027-01-01 2027-12-31 days.csv`
   (one request per date, about 2 minutes per year).
2. `grep -hE "^(HOLIDAY|SPECIAL)," src/main/resources/calendar/nse-calendar.csv > cal.csv`, then
   `awk -F, -f scripts/calendar/reconcile.awk cal.csv days.csv`.
3. Each line printed is a disagreement. Find the NSE circular for it, add the row with the
   circular reference, and re-run until nothing is printed. Update the day counts in
   `NseCalendarFileTest`.

For years before 2024 (no bhavcopy archive in the new format), use daily Nifty 50 history from the
candle provider as the evidence instead: a trading day is a day with an index value. This was
checked against the archive for 2024 and 2025 and matched on all 498 trading days. 2018 to 2023
were reconciled this way on 2026-11-26.

## Urgent change (holiday announced at short notice)

NSE can declare a holiday by circular a few days ahead (for example the 15 Jan 2026 election
holiday). If the normal PR and deploy cannot land in time:

1. Copy the current CSV to the server, add the new `HOLIDAY` row, and set
   `auratrade.marketdata.calendar-file=file:/path/to/that/copy`.
2. Restart the app and check the startup log.
3. Make the same change in git through a PR the same day, deploy it, and remove the override.
   The override must not outlive the PR; otherwise the server and git drift apart.

If a holiday is missed entirely, candles for that day will be absent and the validator will raise
MISSING_TRADING_DAY warnings for the following day. Add the holiday, restart, and re-run the check.

## Reconcile 2014–2017 historical coverage (regime warm-up)

The annual circular transcription in `scripts/calendar/nse-2014-2017-candidates.csv` is **not**
loaded by the runtime. It deliberately contains no COVERS rows: amendments and actual session
records still need reconciliation. Sources are NSE/CMTR/25326, /28337, /31297 and /33746.
For older years the probe supports the legacy Capital Market archive path. Do not interpret all
404s as a holiday calendar: an unavailable historical archive can produce false closures.

For each year, run from Git Bash, for example:

```bash
bash scripts/calendar/probe-nse-trading-days.sh 2017-01-01 2017-12-31 days-2017.csv
python scripts/calendar/verify-calendar-year.py 2017 scripts/calendar/nse-2014-2017-candidates.csv days-2017.csv
````

The verifier requires exactly one observation for every calendar day, rejects unknown HTTP responses
and implausible archive coverage, and reports every discrepancy. Review each mismatch against an
exchange amendment and actual NIFTY daily history. It never writes the production calendar or
adds COVERS. Once the year is fully reconciled, update the runtime CSV with sources, add COVERS,
and extend NseCalendarFileTest with independently verified trading-day counts and exception dates.

Coverage warnings are also checked daily at 08:00 IST when platform job schedules are enabled,
including if the service stays running across the year boundary. Future years must still be reviewed
against the official NSE equity circular; expiry monitoring is automatic, holiday activation is not.

### Alternative evidence: official NIFTY 50 daily index CSV

Use https://www.niftyindices.com/reports/historical-data (Historical Index Data, NIFTY 50,
1 January to 31 December of the year under review, CSV format). Save the export outside git.
If the report omits Index Name, verify the selected index manually. For example:

```bash
python scripts/calendar/verify-calendar-year.py 2014 scripts/calendar/nse-2014-2017-candidates.csv data/nifty50-2014.csv --index-csv
python -m unittest discover -s scripts/calendar -p 'test_verify_calendar_year.py'
```

The CSV adapter rejects duplicate/out-of-year dates, non-NIFTY-50 named rows, invalid closing values,
and implausible annual/monthly coverage. An absent row is not proof of closure: verify all
mismatches and source completeness independently before adding COVERS. Keep source exports outside git.

2014 exception research (not final verified coverage):
- 22 March special trading: [NSE annual report](https://nsearchives.nseindia.com/global/content/about_us/NSEIL_Annual_Report_2014.pdf), [CSE notice](https://www.cse-india.com/upload/CSE%20Notices%20%26%20Circulars/2014/Notice200314_4.htm).
- 24 April and 15 October election closures: [broker circular index, April](https://zerodha.com/marketintel/circulars/?page=62), [October](https://zerodha.com/marketintel/circulars/?page=61). Obtain original circulars and reconcile actual sessions before activating the year.
