# Operations Center administration

Design: ADR 0090 and 0094. Sign in as an owner and open Operations Center. Each heading below names the area and panel.

## Turn a job, a source or live prices off or on

- A job: Jobs, All jobs, the switch beside the job. Choose until you turn it on again, or a pause.
- A news or data source: Data, Data sources. NSE and BSE announcements are one row: the job
  `exchange-rss-poll` reads all four feeds, and its switch is the switch for them.
- Live prices: Data, Data sources, first row. If the switch is grey, the server's own settings keep them off
  (`auratrade.marketdata.upstox.stream.enabled`).
- A job again for past dates: Jobs, All jobs, Run again beside the job. Only `eod-candles`, `backfill` and
  `regime-snapshot` have past dates; the others say why not.
- Who changed what: Jobs, Who changed what; for sources and live prices Settings, Source changes.

Home, Needs your attention, names a source that is on, whose last try failed and that brought nothing for two of its
intervals. AuraTrade keeps trying. GDELT often refuses with "too many requests"; turn it off if the warning is not useful.

## Reset paper accounts (Settings, Paper account reset)

1. Check that the backup folder is writable: `auratrade.paper.reset.backup-dir` (in Docker `./backups/paper-reset`, written by the non-root user `aura`).
2. Choose all or selected accounts and preview. Read the excluded accounts and the blockers.
3. Type the shown text and your password. Follow the steps on the page.
4. Check the result, then select **Resume accounts**. Autonomy stays off; turn it on yourself under Accounts.

| It says | Do |
| --- | --- |
| Stopped safely; accounts on hold | read the detail, then **Continue**, or **Release hold** if nothing was reset |
| Reset, but you want the old record back | **Restore backup**, then **Release hold** |
| The preview is stale | something changed; preview again |
| Refused while the paper-test scope is on | end the rehearsal first (`paper-test-mode.md`); there is no bypass |

## Fill missing candles (Data, Fill missing data)

Needs the Upstox Analytics token, external fetches on and jobs on; otherwise the page shows the blocker. Choose the timeframe and dates, check coverage, then start. Progress, cancel, retry and reconcile are below. "Provider has no candle" means it was asked and answered with nothing.

## Import an exchange year or an amendment (Data, Trading calendar)

1. Download the circular for the **Capital Market segment** (NSE/CMTR/…) from nseindia.com. The F&O circular is not enough.
2. Enter the address, number, date and PDF, and one row per line. For an amendment start with **Amend from this version**.
3. Compare the shown changes with the PDF, then import. No restart is needed.

Rows for 2027, read from NSE/CMTR/78111 of 2026-12-22 (`https://nsearchives.nseindia.com/content/circulars/CMTR78111.pdf`, SHA-256 `67179449b20e0a7d1666b654b527a152fee7afe3fbf1acc21871be9722b9f73a`). Compare them again before importing:

```
2027-01-26, HOLIDAY, Republic Day
2027-03-10, HOLIDAY, Id-Ul-Fitr (Ramadan Eid)
2027-03-22, HOLIDAY, Holi
2027-03-26, HOLIDAY, Good Friday
2027-04-14, HOLIDAY, Dr. Baba Saheb Ambedkar Jayanti
2027-04-15, HOLIDAY, Shri Ram Navami
2027-04-19, HOLIDAY, Shri Mahavir Jayanti
2027-05-17, HOLIDAY, Bakri Id
2027-06-16, HOLIDAY, Muharram
2027-10-29, SPECIAL, Diwali Laxmi Pujan (Muhurat Trading)
```

The Muhurat session has no hours yet. Amend this version when NSE publishes them.

## Track B (Strategies, OMEGA paper trades and forecasts)

Settings: `auratrade.omega.link.track=B`, `key-id` and `peer-key-id` starting with `track-b-`, their own key files, and no `sectors`, `from`, `to` or `fixture-account-id`. Use a database that has never served Track A. Then choose the paper account in that panel. Turning it off works at any time; orders already proposed still need a decision.
