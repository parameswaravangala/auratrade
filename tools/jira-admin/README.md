# AuraTrade Jira administration

This Node 24 toolkit implements a read-only audit and provisioning plan, idempotent creation of missing company-managed component projects, resume/verification, and a recovery snapshot for the existing SCRUM issues. Run from the repository root using a trusted shell. The project manifest is site-bound.

## Local authentication

Use an approved Atlassian account with the minimum permissions for the step. Create an API token in your [Atlassian account security settings](https://id.atlassian.com/manage-profile/security/api-tokens). The client uses direct-site Basic authentication, so use an approved token compatible with that endpoint. Enter it at the hidden prompt. Do not place tokens in a file, command history, Jira, GitHub, or chat.

```powershell
$env:JIRA_BASE_URL = 'https://parameswara-vangala.atlassian.net'
$env:JIRA_EMAIL = Read-Host 'Atlassian account email'
$env:JIRA_API_TOKEN = Read-Host 'Atlassian API token' -MaskInput
node tools/jira-admin/admin.mjs audit
node tools/jira-admin/admin.mjs plan
node --test tools/jira-admin/admin.test.mjs
```

`-MaskInput` requires PowerShell 7.2 or later. Remove the environment variables from the shell after use.

## Provisioning and verification

Review the dry run, site subscription and account permissions. Run a single apply session. Provide the approved lead's Jira account ID with `--lead`.

```powershell
node tools/jira-admin/admin.mjs apply --lead '<Jira account ID>'
node tools/jira-admin/admin.mjs verify
```

Use `resume --lead '<Jira account ID>'` after a partial failure. The command re-reads existing projects. It fails on a key collision or project name/style mismatch and does not retry a project creation POST automatically. It creates component projects using Jira's company-managed Scrum template. Use the reviewed Jira admin workflow separately for sharing schemes, permission changes, and cross-project board configuration.

## Migration preparation and recovery

Run `recovery --out '<new absolute path in an access-controlled non-repository folder>'`. The snapshot contains current issue IDs and keys, fields, comments, changelogs, attachment metadata, sprint fields, and links when visible to the account. Store it under access controls and export attachment binaries separately where present. Verify permissions and export completeness before migration. The proposed target mapping is in `config.json`.

Obtain explicit approval before any move. Use Jira's supported bulk move. Preview the destination work type, workflow status, sprint/estimate fields, and cross-project parents first. Move an approved pilot, verify old-key redirects and stable numeric IDs, compare issue history/relationships and sprint/estimate fields, then schedule the remaining moves. If a stage fails, stop the remaining moves and reconcile by stable ID. Never recreate or delete legacy issues as recovery. This toolkit does not call the move endpoint.

## Automation boundary

The review evaluator is an offline decision helper. A production adapter must authenticate the event, query current GitHub state using least privilege, verify repo/issue/SHA association, and persist the event identity and transition result. It must distinguish independent review, test acceptance, product approval, deployment and post-release verification. The toolkit does not dispatch agents, create workflow rules, start sprints, deploy or advance production issues.

- [Jira project REST API](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-projects/)
- [Jira bulk move REST API](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-bulk-operations/)
