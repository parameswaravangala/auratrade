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

Not yet an autonomous engineering worker: no model gateway, repository mutation adapter, sandbox, continuous service, Jira intake or independently verified acceptance gates. Next slice adds a supervised worker and read-only repository inspection adapter, then sandboxed implementation and reviewed pull requests. Until deployed and tested, do not describe this as 24/7 operational. No auto-merge or live trading permissions.
