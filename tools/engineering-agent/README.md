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

Slice 2 adds a supervised polling worker with a deliberately restricted read-only repository inventory task. Run it against a trusted local Git checkout, using a persistent queue database outside the checkout. It does not execute repository code or accept arbitrary commands. Slice 3 adds dedicated CI. Slice 4 adds bounded read-only Jira intake. No model gateway, repository mutation adapter, sandbox or independently verified business acceptance gates yet. Next: validate current-head CI and integrate an authorized provider-neutral planning interface. Until deployed and tested, do not describe this as 24/7 operational. No auto-merge or live trading permissions.

## Supervised worker

```sh
python queue_runtime.py --db /path/to/agent.db enqueue inspect-001 '{"kind":"repo_inspect","commit":"REPLACE_WITH_40_CHARACTER_COMMIT_SHA"}'
python worker.py --db /path/to/agent.db --repo /path/to/trusted/checkout --once
python queue_runtime.py --db /path/to/agent.db status
```

Replace the placeholder with an existing full commit SHA. Omit `--once` for continuous polling. Run under an external process supervisor with a restricted account and persistent storage. The worker does not clone, fetch, submit PRs, run builds or contact AI providers. A failed lease renewal withholds completion. The inventory is evidence of a pinned tree only, not evidence of business capability acceptance. Unit/integration tests must run before release.

## Jira intake (slice 4)

Create a private JSON file outside the checkout mapping explicitly authorized issue keys to existing full commit SHAs, e.g. `{"AT-32":"<full SHA>"}` (replace placeholder). Only AT project issues in the Jira `new` status category and carrying label `engineering-agent-readonly` are eligible. Both local allowlisting and Jira label are required. Use a least-privilege service identity; set `AURA_JIRA_EMAIL` and `AURA_JIRA_TOKEN` via the deployment secret mechanism, never in source or queue data. Run `python jira_intake.py --db /path/to/agent.db --authorized /path/to/authorized.json`. Run periodically under an external supervisor. Intake only reads metadata from the configured Atlassian site; redirects are rejected. It does not write Jira, interpret issue text as commands, or execute AI. Existing job IDs deduplicate by issue + operation + commit, even if priority changes. Eligibility is checked at intake time, not continuously; revoke queued work operationally before it runs if approval changes. No live credentials, labels, or service deployment have been configured by this PR. Tests use mock Jira responses. The CLI checks at most 100 locally allowed keys per invocation.
