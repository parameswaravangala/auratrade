# ADR 0089: A signed, durable link to Omega

- **Status:** Proposed (founder approved the scope on 2026-12-22; independent review pending)
- **Date:** 2026-12-23
- **Decision owners:** AuraTrade owner
- **Scope:** two-way observation, recommendation and paper-outcome messages. Paper only.

## Context

OM-36 gave us a file handoff for single synthetic research runs. A continuous loop needs observations going out, recommendations coming in, and the paper outcome going back, without losing or repeating anything when either process stops.

## Options

| Option | For | Against |
| --- | --- | --- |
| Extend the OM-36 file handoff | exists, no network | needs a shared disk and timers; ordering and acknowledgement would be rebuilt on file names |
| Message broker (Kafka, RabbitMQ) | delivery semantics built in | a new service to run and secure for a few messages a day; still needs an outbox and an idempotent consumer |
| **One signed HTTP endpoint, outbox and inbox in each side's own database** | no new service; the message commits with the business change | we own the protocol, about 1,000 lines of Java |

## Decision

- Omega makes every request; AuraTrade serves `POST /api/v1/omega-link/exchange` and has no timer. The endpoint has no session and no CSRF token. Each request needs a valid Ed25519 signature, a fresh timestamp and an unused nonce. It answers 404 while the link is off, which is the default.
- The canonical form is the one from OM-36. V90 adds the outbox, inbox, nonces, sent observations, recommendations and reconciliations.
- A message is acknowledged when stored, applied once and in sequence, each in its own transaction. A deterministic refusal is a dead letter at once; another failure is retried on later requests, then becomes one. The owner can replay it.
- **A recommendation is untrusted input.** It never becomes more than a PROPOSED order that a person decides. Account rules size it and may refuse it; Omega's weight can only make it smaller. What is only a warning for a manual buy (stale prices, the regime filter) refuses it here.
- **Unqualified means research-only.** There is no setting that marks a recommendation as qualified. The one exception is a named paper-test account that has the OM-27 marker and scope, and it is labelled `PAPER_FIXTURE` everywhere.
- Feedback is derived from the paper ledger, not from events, so a missed step heals on the next request.
- Observations state when we knew them (`available_at` is the ingestion time). A missing or suspicious bar is sent as a defect, never filled in.

## Consequences

- Omega accepts market dates up to 2019-12-31 only, so settings with a later `to` fail startup. **The link cannot carry current market data until the founder decides otherwise in Omega.**
- AuraTrade has no bid-ask spread and no numeric news sentiment or event severity. The spread is a stated assumption, and without it Omega proposes nothing. News without a stored number is not sent.
- While Omega is down nothing is processed here either; an Omega exit that was not decided in time is proposed again on its next request. The account's own stops do not depend on the link.

## Verification

`OmegaLinkIT` (endpoint, ordering, dead letters, research-only default) and `OmegaLinkEndToEndIT` (both real processes with faults). See `docs/runbooks/omega-link.md`.
