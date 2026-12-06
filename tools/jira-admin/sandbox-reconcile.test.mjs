import test from "node:test";
import assert from "node:assert/strict";
import { reconcile } from "./sandbox-reconcile.mjs";

function sandbox(from, conclusion = "success", staleReview = false, draft = false, boundIssue = "10064") {
  const repository = "parameswaravangala/auratrade";
  const head = "a".repeat(40);
  const writes = [];
  const statuses = { "1": "In Progress", "2": "Code Review", "3": "Acceptance Testing", "4": "Rework Required" };
  const github = async path => {
    if (path.endsWith("reviews?per_page=100")) {
      return [{ id: 1, state: "APPROVED", user: { id: 12 }, commit_id: staleReview ? "b".repeat(40) : head }];
    }
    if (path.includes("/check-runs?")) {
      return { total_count: 1, check_runs: [{ id: 2, name: "build", head_sha: head, status: "completed",
        conclusion, app: { slug: "github-actions" } }] };
    }
    return { number: 169, state: "open", draft, user: { id: 11 }, base: { ref: "main", repo: { full_name: repository } },
      head: { ref: "SCRUM-34-jira-admin", sha: head, repo: { full_name: repository } } };
  };
  const jira = async (path, options = {}) => {
    assert.match(path, /^\/rest\/api\/3\/issue\/AT-31(?:[/?]|$)/);
    if (options.method) writes.push(options.method);
    if (options.method === "POST") {
      from = statuses[options.body.transition.id];
      return;
    }
    if (path.endsWith("/transitions")) {
      return { transitions: Object.entries(statuses).map(([id, name]) => ({ id, to: { name } })) };
    }
    if (path.includes("/properties/")) return null;
    return { key: "AT-31", id: boundIssue, fields: { status: { name: from } } };
  };
  return { run: () => reconcile({ github, jira, checkNames: ["build"], reviewerIds: ["12"] }), writes };
}

test("a draft moves only the bound sandbox issue into progress", async () => {
  const fixture = sandbox("To Do", "success", false, true);
  assert.equal((await fixture.run()).decision, "In Progress");
  assert.deepEqual(fixture.writes, ["PUT", "POST", "PUT"]);
});

test("independent approval and green current-head CI permit acceptance once", async () => {
  const fixture = sandbox("Code Review");
  assert.equal((await fixture.run()).decision, "Acceptance Testing");
  assert.equal((await fixture.run()).outcome, "held");
  assert.deepEqual(fixture.writes, ["PUT", "POST", "PUT"]);
});

test("failed current-head CI routes review to rework", async () => {
  const fixture = sandbox("Code Review", "failure");
  assert.equal((await fixture.run()).decision, "Rework Required");
  assert.deepEqual(fixture.writes, ["PUT", "POST", "PUT"]);
});

test("stale approval and unexpected Jira issue ID cannot transition", async () => {
  const stale = sandbox("Code Review", "success", true);
  assert.equal((await stale.run()).outcome, "held");
  assert.deepEqual(stale.writes, []);
  const wrong = sandbox("Code Review", "success", false, false, "10065");
  await assert.rejects(wrong.run(), /Unexpected Jira sandbox issue/);
  assert.deepEqual(wrong.writes, []);
});
