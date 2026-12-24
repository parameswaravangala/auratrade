# ADR 0092: Every tab of the stock page, for any NSE share

Status: accepted.

## Decision

- Five of the seven tabs were placeholders. All seven now show data for any NSE share, in the NIFTY 500 or not.
- The page and its tabs read `/api/v1/market/stocks/{symbol}/...` (any signed-in user) in place of `/dev/...`, which
  exists in the dev profile only. OMEGA's reading of a share is for the owner: `/api/v1/owner/stocks/{symbol}/omega`.
- Company figures, shareholding, dividends, competitors and options come from Upstox with the read-only analytics token
  (`marketdata.UpstoxCompanySource`). They are kept in memory for six hours (options one minute) and never stored. They
  are for reading: no strategy, ranking or order uses them.
- A part that Upstox does not answer is named as missing. It is never shown as "none". A failure is kept for one minute,
  so a broken source is not asked over and over.
- Upstox leaves gaps between years for small companies (March 2026, then March 2006). Growth is shown only between years
  that follow each other, and the years before a gap are left out.
- Peers are the competitors Upstox names. Their returns come from our own daily closes, and a peer whose last close is
  older than the others shows no returns.
- Filings are the stored NSE and BSE announcements; the same document twice is shown once.
- Cards that need the dev profile are left out where that profile is off, instead of shown empty.
