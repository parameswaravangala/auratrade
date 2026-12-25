# ADR 0090: Reset, backfill and calendar as owner operations, and Track B on the Omega link

- **Status:** Proposed (founder directives of 2026-12-23 on PR 257; independent review pending); page layout replaced by ADR 0094
- **Date:** 2026-12-23
- **Decision owners:** AuraTrade owner
- **Scope:** Operations Center administration, paper accounts, market data, Omega link. Paper only.

## Context

Three recurring operations needed a developer: starting paper accounts again, filling missing candles, and adding an exchange year. The founder also approved a second Omega track for operational paper research that does not wait for scientific qualification. All four can damage evidence if they are done casually.

## Decision

### Transaction reset (V91)

Replaces the one-call reset of ADR 0085, which now answers 410.

- **Preview, then a bound confirmation.** The preview counts rows per account. Its digest covers the scope and the rows, and the owner types a text derived from it. If anything changed, the reset is refused as stale. The owner's password is asked again.
- **A durable operation, not a request:** `DRAIN → BACKUP → RESET → RECONCILE → AWAITING_RESUME`. A database trigger refuses paper writes to a held account from anything except the operation, so no job, message or browser can write in between.
- **Backup before anything is removed:** a file with a checksum and an append-only copy in the database. Without both, nothing is reset. `restore` puts the exact rows back.
- **The reset is one transaction for all accounts.** The accounts stay on hold until the owner resumes them, and only after counts and balances match.
- **Reset epoch.** Each reset raises the account's epoch and time. An Omega recommendation created before it is BLOCKED, however late it arrives.
- **Excluded:** accounts with the OM-27 marker, accounts with historical exposure, and closed accounts. While the paper-test scope is on, every reset is refused. There is no override.

### Missing candles (V92)

- Expected sessions come from the calendar, stored ones from `candle`. The dry run shows gaps, provider calls and limits. The start is bound to its digest.
- It only inserts what is absent and never changes a stored candle. A gap whose neighbours differ by more than 2% in scale is refused rather than mixed.
- A day the provider has no candle for is recorded as unrecovered and shown as such. Nothing is invented.

### Exchange calendar (V93)

- The packaged file stays the verified history. An imported circular is a version on top: source address on nseindia.com, circular number, date, the PDF and its SHA-256, and the owner's statement that the rows were compared.
- A day up to today cannot change. A session without published hours is stored without hours and is flagged.
- The running calendar is replaced in one step after commit.

### Track B (V94)

| | Track A (default) | Track B |
| --- | --- | --- |
| Purpose | qualification | operational paper research |
| Market data sent to Omega | sessions up to 2019-12-31 | none; Omega fetches its own |
| Key ids | any except `track-b-` | must start with `track-b-` |
| Provenance accepted | not `PROSPECTIVE` | `PROSPECTIVE` only |
| Can trade on paper | labelled fixture account | the one account the owner activates |

- The first exchange pins the database to its track for good. The other track is refused.
- An activated account receives PROPOSED orders under its own risk rules. Protected, paused and scoped accounts cannot be activated.
- A top-10 forecast is stored once per session and a trigger refuses changes; only its outcome is added. **Our own receipt time decides whether it was made in time**, not the time in the message. It is never an order.
- Track B also carries news (V96): `NEWS_WATCH`, a session's reading list; `BREAKING_NEWS`, headlines several publishers carry; and `NEWS_PICKS`, an experimental second list made with news, once per session, beside the forecast and never instead of it. They are stored as received, shown to the owner, and never reach an order or a forecast. By the owner's decision of 2026-12-24 the Radar shows `NEWS_PICKS` as its only OMEGA list; the forecast is still received and is the measure it is compared with. During the session `LIVE_LIST` (V97) carries each later version of that list, with when and why a share was added and how far it had already moved; the Radar shows the newest and, under it, the morning list unchanged with which of its shares are still recommended; every version is kept, and only the morning list is judged. `SHARE_NEWS` (V98) carries stories by company with a cautious word-based meaning (good, bad, unclear, grave). AuraTrade alone combines it with what a paper account holds, its cash, its risk and size limits, its stop and the live price, and suggests adding, holding, reducing, exiting or reviewing. `SELF_REVIEW` (V100) is OMEGA's own review of its list, once per session after the close: the result beside the market, why picks failed, which big gainers it missed, and how the fixed changes it is testing do; the owner sees it on Omega Research and AuraTrade does nothing with it. A suggestion is shown, recorded when it changes so that it can be judged later, and warned about when a holding looks at risk; it never creates an order.
- Track B results are research. Nothing here can mark a strategy as qualified.

## Alternatives

- **SQL scripts and runbooks:** no preview, no hold, no restore.
- **Reset by opening new accounts:** keeps everything, but loses identity, settings and holder. Cloning (ADR 0079) still covers that wish.
- **Add 2027 to the packaged file:** a deployment for each amendment. The file remains the fallback.
- **A date override on the Track A link:** rejected, because it would weaken the guard that protects the evaluation data.

## Consequences

- Omega's Track B does not send ENTER messages yet; it sends forecasts and outcomes. Its runner is also not connected to the link yet. Both are Omega work.
- One deployment serves one track. Running both needs two databases.
- Index and benchmark gaps are healed by the EOD job, not by this screen.
