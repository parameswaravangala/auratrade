# ADR 0064: Evidence-first Market Intelligence Agent ledger

- Status: Proposed
- Date: 2026-12-01

## Decision

Store each source-document revision independently using source name, external identifier, canonical
URL, published/seen/available timestamps, licence metadata and a SHA-256 content hash. A repeated
source identifier with identical content is idempotent; changed content creates a new evidence
revision rather than overwriting the earlier record.

Classified events reference source documents and preserve deterministic event type, materiality,
issuer mention, canonical resolver outcome and point-in-time timestamps. An instrument foreign key
is populated only for an unambiguous canonical symbol/ISIN resolver match. Ambiguous and unresolved
mentions remain visible for review. Facts and any future model interpretation occupy separate
fields and have separate publication states.

No alert or event interpretation is allowed to place or modify an order. LLM output must be
validated against source evidence and quarantined when facts or citations cannot be verified.

## Phase 1 boundary

This schema establishes durable evidence and deterministic issuer-resolution semantics. Source
connectors, taxonomy rules, constrained LLM interpretation, price-reaction context, briefings,
watchlists, inbox and email delivery remain incremental work tracked by issue #82.
