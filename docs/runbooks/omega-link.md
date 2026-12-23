# Omega link

Design: ADR 0089. The link is off by default. Nothing on it can place an order; a person decides every paper trade.

## Acceptance run (labelled synthetic fixture)

Needs Docker, Python 3.12 with Omega's dependencies, and an Omega checkout. About 9 minutes. From Git Bash:

```bash
./mvnw test-compile failsafe:integration-test failsafe:verify \
  -Dit.test=OmegaLinkEndToEndIT -Dfailsafe.failIfNoSpecifiedTests=false \
  -Domega.repo=C:/WorkSpace/omega
```

It starts a disposable PostgreSQL, this application and the Omega bridge, and streams synthetic prices over 2018 trading days with a simulated clock. Without `omega.repo` the test is skipped, so CI does not run it.

Results are in `target/omega-link-e2e`: `summary.txt`, `events.txt`, `bridge.log`, `omega-verify.json` (hash chain and replay) and `trace-*` (the raw messages about one recommendation, from each side). It proves the plumbing and controls, not that a recommendation is worth following.

## Settings (`auratrade.omega.link.*`)

| Setting | Meaning |
| --- | --- |
| `enabled` | default false; an enabled but incomplete link stops startup |
| `private-key`, `key-id` | our Ed25519 key (PEM), readable by its owner only |
| `peer-public-key`, `peer-key-id` | Omega's public key |
| `sectors.<SYMBOL>` | the 4 to 40 shares to send, each with its sector |
| `from`, `to` | sessions to send; `to` may not be after 2019-12-31 (Omega's policy) |
| `assumed-spread` | stated bid-ask spread; without it Omega proposes nothing |
| `track` | `A` (default) or `B`; see `operations-administration.md` for B |
| `fixture-account-id` | acceptance only: the marked paper-test account |

Never commit keys. The request guard still limits the endpoint to local callers.

## Watching it

Radar, panel "Omega recommendations", or as owner:

- `GET /api/v1/owner/omega-link/status`: queues, last contact, last reconciliation
- `GET /api/v1/owner/omega-link/recommendations`, `GET .../trace/{recommendationId}`
- `GET .../dead-letters`, `POST .../dead-letters/in/{seq}/replay`

| Sign | Meaning | Do |
| --- | --- | --- |
| `Omega link request refused: BAD_SIGNATURE` or `WRONG_PARTY` | keys or key ids differ | compare both sides' settings; the bridge exits with code 3 |
| `STALE_ENVELOPE` | clocks more than 5 minutes apart | fix the clock |
| dead letter `UNKNOWN_SYMBOL`, `TYPE`, `RECOMMENDATION` | Omega sent something we do not accept | fix the cause, then replay |
| `MISMATCH` | the two sides differ | stop the bridge, compare both traces; do not edit rows |
| outbox stays pending | the bridge is not running | start it; nothing is lost |
