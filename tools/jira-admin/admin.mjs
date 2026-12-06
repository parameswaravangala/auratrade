import { readFile, realpath, writeFile } from "node:fs/promises";
import { dirname, isAbsolute, relative } from "node:path";
import { fileURLToPath } from "node:url";
import { parseArgs } from "node:util";
import { credentialHeader, dependencyAudit, ensureProjects, migrationPlan, projectPlan } from "./logic.mjs";

const config = JSON.parse(await readFile(new URL("./config.json", import.meta.url), "utf8"));
const { positionals, values } = parseArgs({
  allowPositionals: true,
  options: { lead: { type: "string" }, out: { type: "string" } }
});
const mode = positionals[0] ?? "plan";
const valid = ["audit", "plan", "apply", "resume", "verify", "recovery"];
const permissions = "ADMINISTER,ADMINISTER_PROJECTS,BROWSE_PROJECTS,BULK_CHANGE,MANAGE_SPRINTS,MOVE_ISSUES";
const site = process.env.JIRA_BASE_URL ?? config.site;
const api = "/rest/api/3";
const agile = "/rest/agile/1.0";
const esc = encodeURIComponent;

async function request(path, options = {}) {
  const response = await fetch(new URL(path, site), {
    ...options,
    redirect: "error",
    signal: AbortSignal.timeout(20000),
    headers: {
      authorization: credentialHeader(process.env.JIRA_EMAIL, process.env.JIRA_API_TOKEN),
      accept: "application/json",
      "content-type": "application/json"
    }
  });
  if (!response.ok) throw new Error(options.method === "POST" ? "Jira POST failed (HTTP " + response.status + ")" : "Jira read failed (HTTP " + response.status + ")");
  if (response.status === 204) return null;
  return response.json();
}

async function collect(path, field = "values") {
  const results = [];
  let startAt = 0;
  for (;;) {
    const page = await request(path + (path.includes("?") ? "&" : "?") + "maxResults=50&startAt=" + startAt);
    const values = page[field];
    if (!Array.isArray(values)) throw new Error("Unexpected Jira pagination response.");
    results.push(...values);
    startAt += values.length;
    if (page.isLast === true || startAt >= page.total || values.length === 0) return results;
  }
}

const projects = () => collect(api + "/project/search");
const scope = [config.master, config.legacy, ...Object.keys(config.projects)];
async function readPermissions(projectKey) {
  const result = await request(api + "/mypermissions?permissions=" + permissions +
    (projectKey ? "&projectKey=" + esc(projectKey) : ""));
  return Object.fromEntries(Object.entries(result.permissions).map(([key, item]) => [key, item.havePermission]));
}

async function readIssues(jql, allFields = false) {
  const output = [];
  let nextPageToken;
  const seen = new Set();
  do {
    const params = new URLSearchParams({
      jql,
      maxResults: "100",
      fields: allFields ? "*all" : "summary,issuetype,parent,issuelinks,status,labels,customfield_10020"
    });
    if (nextPageToken) params.set("nextPageToken", nextPageToken);
    const result = await request(api + "/search/jql?" + params);
    output.push(...result.issues);
    nextPageToken = result.nextPageToken;
    if (seen.has(nextPageToken)) throw new Error("Repeated Jira page token.");
    if (nextPageToken) seen.add(nextPageToken);
  } while (nextPageToken);
  return output;
}

const legacyJql = "key in (" + Object.keys(config.migration).join(",") + ") ORDER BY key";
const programJql = visible => "project in (" + visible.filter(project => scope.includes(project.key)).map(project => project.key).join(",") + ") ORDER BY key";

async function recovery() {
  if (!values.out) throw new Error("Recovery mode requires --out with a new access-controlled file outside the repository.");
  const workspace = await realpath(fileURLToPath(new URL("../../", import.meta.url)));
  if (!isAbsolute(values.out)) throw new Error("Recovery mode requires an absolute output path.");
  const destination = relative(workspace, await realpath(dirname(values.out)));
  if (destination === "" || (!isAbsolute(destination) && destination !== ".." && !/^\.\.[\\/]/.test(destination))) {
    throw new Error("Recovery mode requires a path outside the repository.");
  }
  const issues = await readIssues(legacyJql, true);
  if (issues.length !== Object.keys(config.migration).length) throw new Error("Legacy issue inventory changed. Reconcile before taking a migration snapshot.");
  for (const issue of issues) {
    const url = api + "/issue/" + esc(issue.id);
    issue.comments = await collect(url + "/comment", "comments");
    issue.changelog = await collect(url + "/changelog");
    issue.remoteLinks = await request(url + "/remotelink");
  }
  const snapshot = { createdAt: new Date().toISOString(), site, migration: migrationPlan(config, issues), issues };
  await writeFile(values.out, JSON.stringify(snapshot, null, 2) + "\n", { flag: "wx", mode: 0o600 });
  console.log(JSON.stringify({ issues: issues.length, snapshotWritten: true, attachmentBinariesIncluded: false }));
}

async function main() {
  if (!valid.includes(mode) || positionals.length > 1) throw new Error("Expected audit, plan, apply, resume, verify or recovery.");
  if (site !== config.site) throw new Error("JIRA_BASE_URL must exactly match the configured AuraTrade site.");
  if (mode === "recovery") return recovery();
  if (mode === "apply" || mode === "resume") {
    if (!values.lead) throw new Error("Apply requires an explicit Jira lead account ID via --lead.");
    if (!(await readPermissions()).ADMINISTER) throw new Error("Company-managed Jira project creation requires Administer Jira.");
    const existing = await projects();
    if (existing.find(project => project.key === config.master)?.style !== "classic") {
      throw new Error("Company-managed master project AT was not visible.");
    }
    // New projects inherit the standard company-managed template; scheme
    // sharing and permission edits are a separately reviewed admin operation.
    const plan = await ensureProjects(config, projects, project => request(api + "/project", {
      method: "POST",
      body: JSON.stringify({
        key: project.key, name: project.name, projectTypeKey: "software",
        projectTemplateKey: config.template, leadAccountId: values.lead, assigneeType: "UNASSIGNED"
      })
    }));
    console.log(JSON.stringify(plan, null, 2));
    if (plan.some(project => project.action !== "reuse")) process.exitCode = 2;
    return;
  }

  const visible = await projects();
  const [issues, global, master, legacy, masterBoard, legacyBoard, masterSprints, legacySprints] = await Promise.all([
    readIssues(programJql(visible)), readPermissions(), readPermissions(config.master), readPermissions(config.legacy),
    request(agile + "/board/" + config.masterBoard + "/configuration"),
    request(agile + "/board/" + config.legacyBoard + "/configuration"),
    collect(agile + "/board/" + config.masterBoard + "/sprint"),
    collect(agile + "/board/" + config.legacyBoard + "/sprint")
  ]);
  const plan = projectPlan(config, visible);
  const sprintOrder = new Map([...masterSprints, ...legacySprints].filter(sprint => sprint.startDate)
    .map(sprint => [sprint.id, Date.parse(sprint.startDate)]));
  for (const issue of issues) {
    const sprint = issue.fields.customfield_10020?.find(sprint => sprint.state !== "closed");
    issue.sprintOrder = sprintOrder.get(sprint?.id);
  }
  const output = {
    mode, visibleProjects: visible.filter(project => scope.includes(project.key)).map(project => project.key),
    permissions: { global, master, legacy }, masterBoard, legacyBoard, masterSprints, legacySprints,
    provisioning: plan, migration: migrationPlan(config, issues), legacyDependencies: dependencyAudit(issues)
  };
  console.log(JSON.stringify(output, null, 2));
  if (mode === "verify" && plan.some(project => project.action !== "reuse")) process.exitCode = 2;
}

try {
  await main();
} catch (error) {
  // HTTP response bodies and request headers may include sensitive information.
  console.error(error.message.startsWith("Jira ") || error.message.startsWith("Set JIRA_") ||
    /^(Expected |Apply requires |Company-managed |Legacy issue |Recovery mode |Project key |JIRA_BASE_URL |Unexpected Jira |Repeated Jira )/.test(error.message)
    ? error.message : "Jira administration failed. Check connectivity and local file permissions.");
  process.exitCode = 1;
}
