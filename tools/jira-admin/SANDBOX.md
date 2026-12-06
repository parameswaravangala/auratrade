# SCRUM-34 Jira sandbox reconciliation

Run the pre-merge pilot from a trusted checkout of the `SCRUM-34-jira-admin` branch. The reconciler reads canonical GitHub state for PR #169 and only writes to AT-31, including its stable Jira issue ID. It accepts one invocation at a time. It requires the actual sandbox statuses and transitions, and it stops on unavailable or ambiguous transitions.

Provide a GitHub token with repository pull-request and checks read access, and Jira credentials limited to reading, transitioning and writing issue properties on the sandbox issue. Set `SANDBOX_CHECKS` to the comma-separated exact names of required GitHub Actions checks and `SANDBOX_REVIEWERS` to the comma-separated numeric GitHub user IDs of authorized independent reviewers. Set `GITHUB_TOKEN`, `JIRA_EMAIL` and `JIRA_API_TOKEN` through an approved secret store. Keep credentials out of repository files and logs.

Run:

```sh
node --test tools/jira-admin/admin.test.mjs tools/jira-admin/sandbox-reconcile.test.mjs
node tools/jira-admin/sandbox-reconcile.mjs
```

The sandbox requires To Do → In Progress, In Progress → Code Review, Code Review → Rework Required or Acceptance Testing, Rework Required → Code Review or Acceptance Testing, and Acceptance Testing → Rework Required. A successful transition writes issue-property evidence keyed by the reconciled GitHub state. Inspect Jira history after a timeout before retrying a pending transition. Invoke again to confirm duplicate reconciliation is harmless. A stale event cannot supply the head SHA because every invocation fetches the current PR itself.

This is a single-issue, manually invoked pilot. Automated event delivery, shared transition coordination, and Jira workflow provisioning remain follow-up work within SCRUM-34. Product approval, release and Done are outside the pilot's transition scope.
