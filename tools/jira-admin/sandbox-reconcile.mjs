import { createHash } from "node:crypto";
import { credentialHeader, reviewDisposition } from "./logic.mjs";

const repository = "parameswaravangala/auratrade";
const sandbox = "AT-31";
const sandboxId = "10064";
const expectedBranch = "SCRUM-34-jira-admin";
const jiraOrigin = "https://parameswara-vangala.atlassian.net";
const prPath = "/repos/" + repository + "/pulls/169";

export async function reconcile({ github, jira, checkNames, reviewerIds }) {
  const pr = await github(prPath);
  if (pr.number !== 169 || pr.state !== "open" || pr.base?.ref !== "main" ||
      pr.base?.repo?.full_name !== repository || pr.head?.repo?.full_name !== repository ||
      pr.head?.ref !== expectedBranch || !/^[a-f0-9]{40}$/.test(pr.head.sha)) {
    throw new Error("Unexpected sandbox pull request binding.");
  }
  const head = pr.head.sha;
  const [reviews, runs] = await Promise.all([
    github(prPath + "/reviews?per_page=100"),
    github("/repos/" + repository + "/commits/" + head + "/check-runs?filter=all&per_page=100")
  ]);
  if (!Array.isArray(reviews) || reviews.length >= 100 || !Array.isArray(runs.check_runs) ||
      runs.total_count > runs.check_runs.length) {
    throw new Error("Incomplete GitHub evidence.");
  }
  const disposition = reviewDisposition({
    head,
    author: String(pr.user.id),
    requiredChecks: checkNames,
    checks: runs.check_runs.map(run => ({
      head: run.head_sha,
      name: run.name,
      order: run.id,
      authorized: run.app?.slug === "github-actions",
      state: run.status !== "completed" ? "pending" :
        run.conclusion === "success" ? "success" : "failed"
    })),
    reviews: reviews.filter(review => review.state !== "COMMENTED" && review.state !== "PENDING").map(review => ({
      head: review.commit_id,
      reviewer: String(review.user?.id),
      order: review.id,
      authorized: reviewerIds.includes(String(review.user?.id)),
      state: review.state.toLowerCase()
    }))
  });

  const path = "/rest/api/3/issue/" + sandbox;
  const issue = await jira(path + "?fields=status");
  if (issue.id !== sandboxId || issue.key !== sandbox) throw new Error("Unexpected Jira sandbox issue.");
  const from = issue.fields.status.name;
  const decision = pr.draft ? "In Progress" : disposition === "rework" ? "Rework Required" :
    disposition === "acceptance-testing" ? "Acceptance Testing" : "Code Review";
  const permitted = {
    "To Do": ["In Progress"],
    "In Progress": ["Code Review"],
    "Code Review": ["Rework Required", "Acceptance Testing"],
    "Rework Required": ["Code Review", "Acceptance Testing"],
    "Acceptance Testing": ["Rework Required"]
  };
  const evidence = {
    checks: runs.check_runs.map(run => [run.id, run.status, run.conclusion]).sort((a, b) => a[0] - b[0]),
    reviews: reviews.map(review => [review.id, review.state]).sort((a, b) => a[0] - b[0])
  };
  const event = { head, from, decision, disposition, evidence };
  const digest = createHash("sha256").update(JSON.stringify(event)).digest("hex");
  const auditPath = path + "/properties/auratrade-sandbox-" + digest;
  const prior = await jira(auditPath, { missing: true });
  if (prior?.value?.outcome === "applied") return { ...event, outcome: "duplicate" };
  if (from === decision || !permitted[from]?.includes(decision)) {
    return { ...event, outcome: "held" };
  }
  const { transitions } = await jira(path + "/transitions");
  const matches = transitions.filter(transition => transition.to?.name === decision);
  if (matches.length !== 1) throw new Error("Sandbox transition unavailable or ambiguous: " + decision);
  const [currentPr, currentIssue] = await Promise.all([
    github(prPath),
    jira(path + "?fields=status")
  ]);
  if (currentPr.head?.sha !== head || currentPr.state !== "open" || currentPr.draft !== pr.draft ||
      currentIssue.id !== sandboxId || currentIssue.fields.status.name !== from) {
    throw new Error("Repository or sandbox changed during reconciliation.");
  }
  await jira(auditPath, { method: "PUT", body: { ...event, outcome: "pending" } });
  await jira(path + "/transitions", { method: "POST", body: { transition: { id: matches[0].id } } });
  const applied = await jira(path + "?fields=status");
  if (applied.fields.status.name !== decision) throw new Error("Sandbox transition could not be verified.");
  await jira(auditPath, { method: "PUT", body: { ...event, outcome: "applied" } });
  return { ...event, outcome: "applied" };
}

function client(origin, authorization) {
  return async (path, { method = "GET", body, missing = false } = {}) => {
    const response = await fetch(new URL(path, origin), {
      method,
      headers: { authorization, accept: "application/json", "content-type": "application/json" },
      body: body === undefined ? undefined : JSON.stringify(body),
      redirect: "error",
      signal: AbortSignal.timeout(15_000)
    });
    if (missing && response.status === 404) return null;
    if (!response.ok) throw new Error(method + " " + new URL(origin).hostname + " failed (" + response.status + ").");
    return response.status === 204 ? null : response.json();
  };
}

if (process.argv[1] && import.meta.url === (await import("node:url")).pathToFileURL(process.argv[1]).href) {
  const { GITHUB_TOKEN, JIRA_EMAIL, JIRA_API_TOKEN, SANDBOX_CHECKS, SANDBOX_REVIEWERS } = process.env;
  const split = value => (value ?? "").split(",").map(part => part.trim()).filter(Boolean);
  const checkNames = split(SANDBOX_CHECKS);
  const reviewerIds = split(SANDBOX_REVIEWERS);
  if (!GITHUB_TOKEN || !checkNames.length || !reviewerIds.length || reviewerIds.some(id => !/^\d+$/.test(id))) {
    throw new Error("Configure a GitHub token, required check names and numeric reviewer IDs.");
  }
  const result = await reconcile({
    github: client("https://api.github.com", "Bearer " + GITHUB_TOKEN),
    jira: client(jiraOrigin, credentialHeader(JIRA_EMAIL, JIRA_API_TOKEN)),
    checkNames,
    reviewerIds
  });
  console.log(JSON.stringify(result));
}
