# AuraTrade engineering agent — runtime slice 1

A standalone Python 3.11+ durable single-host work queue. No trading runtime changes, external AI credentials, paid services or broker access. SQLite must be on persistent local storage, not a network filesystem.

Run from this directory:

```sh
python -m unittest -v
python queue_runtime.py --db /path/to/persistent/agent.db enqueue AT-32 'Reconcile one product capability' --priority 100
python queue_runtime.py --db /path/to/persistent/agent.db claim
python queue_runtime.py --db /path/to/persistent/agent.db status
```

The claim returns a lease token; a caller must renew it with `heartbeat ID TOKEN`, then use `finish ID TOKEN --evidence 'verified artifact reference'` or `finish ID TOKEN --error 'failure reason'`. Keep lease tokens and the database private. Never store credentials in descriptions or evidence. A failed job is retried with bounded backoff; exhausted jobs remain visible as dead. The queue enforces local lease ownership, not external GitHub/Jira fencing: before retrying any external mutation, reconcile its idempotency key and existing remote evidence. The evidence field is caller-supplied and not independently verified by this slice.

Slice 2 adds a supervised polling worker with a deliberately restricted read-only repository inventory task. Run it against a trusted local Git checkout, using a persistent queue database outside the checkout. It does not execute repository code or accept arbitrary commands. No model gateway, repository mutation adapter, sandbox, Jira intake or independently verified acceptance gates yet. Next: CI, then model gateway and bounded Jira intake. Until deployed and tested, do not describe this as 24/7 operational. No auto-merge or live trading permissions.

## Supervised worker

```sh
python queue_runtime.py --db /path/to/agent.db enqueue inspect-001 '{"kind":"repo_inspect","commit":"REPLACE_WITH_40_CHARACTER_COMMIT_SHA"}'
python worker.py --db /path/to/agent.db --repo /path/to/trusted/checkout --once
python queue_runtime.py --db /path/to/agent.db status
```

Replace the placeholder with an existing full commit SHA. Omit `--once` for continuous polling. Run under an external process supervisor with a restricted account and persistent storage. The worker does not clone, fetch, submit PRs, run builds or contact AI providers. A failed lease renewal withholds completion. The inventory is evidence of a pinned tree only, not evidence of business capability acceptance. Unit/integration tests must run before release.
