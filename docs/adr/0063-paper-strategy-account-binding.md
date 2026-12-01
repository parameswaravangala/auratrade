# ADR 0063: Bind approved strategies to explicit paper accounts

- Status: Proposed
- Date: 2026-12-01

## Decision

A paper deployment must name an existing active paper account. The lifecycle row stores that account
and a SHA-256 identity derived from the exact strategy reference and validation result captured at
approval. An account can be bound to at most one lifecycle deployment.

Registration does not create accounts, change account configuration, invoke a broker, or bypass the
existing human approval before paper fills. The existing screen-based paper engine remains the
execution mechanism until strategy-plan evaluation is wired into proposal generation in a later
increment. A registration must therefore not be described as proof that the approved plan is already
driving proposals.

Existing lifecycle rows are left unbound and cannot be treated as executable deployments until
explicitly associated with an account.

## Consequences

- The paper-account association is explicit and auditable.
- Re-approval with changed validation evidence produces a different immutable version hash.
- A single account cannot be silently reassigned to another approved lifecycle.
- This is the first slice of issue #80; proposal generation from the bound immutable plan, risk
  enforcement, and full round-trip integration remain required.
