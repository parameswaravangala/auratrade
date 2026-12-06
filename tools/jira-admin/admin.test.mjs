import test from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { credentialHeader, dependencyAudit, ensureProjects, projectPlan, migrationPlan, reviewDisposition } from "./logic.mjs";

const cfg = JSON.parse(await readFile(new URL("./config.json", import.meta.url), "utf8"));
const fakeProject = project => ({ ...project, style: "classic", projectTypeKey: "software" });

test("component apply is idempotent and project-key collisions fail closed", async () => {
  const config = { projects: { ATCORE: "Core" } };
  const projects = [];
  let calls = 0;
  const create = async project => { calls++; projects.push(fakeProject(project)); };
  await ensureProjects(config, async () => projects, create);
  await ensureProjects(config, async () => projects, create);
  assert.equal(calls, 1);
  assert.equal(projectPlan(config, [{ key: "ATCORE", name: "Other" }])[0].action, "conflict");
  await assert.rejects(ensureProjects(config, async () => [{ key: "ATCORE", name: "Other" }], create));
  assert.equal(calls, 1);
});

test("lost create response is reconciled without replaying the POST", async () => {
  const projects = [];
  const config = { projects: { ATCORE: "Core" } };
  let calls = 0;
  await ensureProjects(config, async () => projects, async project => {
    calls++;
    projects.push(fakeProject(project));
    throw new Error("response lost");
  });
  assert.equal(calls, 1);
});

test("migration covers all 34 source keys and keeps stable IDs and parent keys", () => {
  const migration = migrationPlan(cfg, [{ id: "10007", key: "SCRUM-8", fields: { parent: { key: "SCRUM-1" } } }]);
  assert.equal(migration.length, 34);
  assert.deepEqual(migration[7], { id: "10007", oldKey: "SCRUM-8", parent: "SCRUM-1", targetProject: "ATCORE" });
});

test("dependency audit detects cycles, missing targets and later-sprint blockers", () => {
  const issue = (key, edges, sprintOrder) => ({
    key, sprintOrder, fields: { issuelinks: edges.map(next => ({ type: { name: "Blocks" }, outwardIssue: { key: next } })) }
  });
  const result = dependencyAudit([issue("A-1", ["A-2", "A-3"], 2), issue("A-2", ["A-1"], 1)]);
  assert.deepEqual(result.cycles, [["A-1", "A-2", "A-1"]]);
  assert.deepEqual(result.missing, ["A-3"]);
  assert.deepEqual(result.ordering, [["A-1", "A-2"]]);
});

test("review evidence honors independence, current head, reruns and out-of-order inputs", () => {
  const head = "1".repeat(40);
  const check = { head, authorized: true, name: "build", state: "success", order: 3 };
  const review = { head, authorized: true, reviewer: "reviewer", state: "approved", order: 2 };
  const input = { head, author: "developer", requiredChecks: ["build"], checks: [check], reviews: [review] };
  assert.equal(reviewDisposition(input), "acceptance-testing");
  assert.equal(reviewDisposition({ ...input, checks: [check, { ...check, state: "failed", order: 1 }] }), "acceptance-testing");
  assert.equal(reviewDisposition({ ...input, checks: [{ ...check, head: "2".repeat(40) }] }), "hold");
  assert.equal(reviewDisposition({ ...input, reviews: [{ ...review, reviewer: "developer" }] }), "hold");
  assert.equal(reviewDisposition({ ...input, reviews: [review, { ...review, state: "changes_requested", order: 4 }] }), "rework");
});

test("credential validation messages contain no supplied credential", () => {
  assert.throws(() => credentialHeader(undefined, "example-secret"), error => !error.message.includes("example-secret"));
});
