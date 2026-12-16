# OM-36 A6: handoff UI, trusted release adapter and cross-repository smoke test

Scope split out of PR #245 (core handoff, merged to its own branch first). This PR is the scope
record only; no code. Implementation starts after #245 merges.

## Scope
1. **Owner-only UI** for submitting a `power.required_n` run and reading its state, with the label
   `SYNTHETIC / NOT SCIENTIFICALLY VALIDATED` and evaluator status `NOT_RUN` shown on every result.
2. **HTTP tests:** owner allowed; non-owner and anonymous refused; disabled integration refused.
3. **Trusted release adapter:** how the release public key is obtained, pinned and rotated. It must
   not be read from the inbox or outbox.
4. **Pinned cross-repository smoke test:** runs AuraTrade against one exact commit of the Omega
   runner. Current candidate: Omega PR #21 (`feat/OM-36-handoff-runner`, head `376d03e3`, open).

## Dependencies
- PR #245 merged (core handoff, decision window, capacity, failure paths).
- Omega PR #21 merged, or the smoke test pins its exact commit.
- Field-level agreement with Omega on the v1 envelope (request, status, heartbeat, result).

## Acceptance
- UI and HTTP tests green in CI.
- Smoke test passes against the pinned Omega commit, not a branch name.
- Feature stays disabled by default; enabling requires the deployment evidence in
  `docs/runbooks/omega-handoff.md`.
