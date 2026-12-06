export function projectPlan(config, visibleProjects) {
  const byKey = new Map(visibleProjects.map(project => [project.key, project]));
  return Object.entries(config.projects).map(([key, name]) => {
    const project = byKey.get(key);
    if (!project) return { key, name, action: "create" };
    const isMatch = project.name === name && project.projectTypeKey === "software" &&
      project.style === "classic";
    return { key, name, action: isMatch ? "reuse" : "conflict" };
  });
}

export function dependencyAudit(issues) {
  const byKey = new Map(issues.map(issue => [issue.key, issue]));
  const edges = new Map();
  const missing = new Set();
  const ordering = [];
  for (const issue of issues) {
    const successors = new Set();
    for (const link of issue.fields.issuelinks ?? []) {
      if (link.type.name !== "Blocks") continue;
      const next = link.outwardIssue?.key;
      const other = next ?? link.inwardIssue?.key;
      if (!other) continue;
      if (!byKey.has(other)) missing.add(other);
      if (!next) continue;
      successors.add(next);
      const sourceSprint = issue.sprintOrder;
      const targetSprint = byKey.get(next)?.sprintOrder;
      if (Number.isInteger(sourceSprint) && Number.isInteger(targetSprint) && sourceSprint > targetSprint) {
        ordering.push([issue.key, next]);
      }
    }
    edges.set(issue.key, successors);
  }
  const visited = new Set();
  const active = new Set();
  const stack = [];
  const cycles = [];
  function visit(key) {
    if (active.has(key)) {
      cycles.push([...stack.slice(stack.indexOf(key)), key]);
      return;
    }
    if (visited.has(key)) return;
    visited.add(key);
    active.add(key);
    stack.push(key);
    for (const next of edges.get(key) ?? []) visit(next);
    stack.pop();
    active.delete(key);
  }
  for (const key of byKey.keys()) visit(key);
  return { missing: [...missing].sort(), ordering, cycles };
}

export function migrationPlan(config, issues) {
  const byKey = new Map(issues.map(issue => [issue.key, issue]));
  return Object.entries(config.migration).map(([oldKey, targetProject]) => {
    const issue = byKey.get(oldKey);
    return { oldKey, targetProject, id: issue?.id ?? null, parent: issue?.fields.parent?.key ?? null };
  });
}

export function credentialHeader(email, token) {
  if (!email || !token) throw new Error("Set JIRA_EMAIL and JIRA_API_TOKEN in the current shell.");
  return "Basic " + Buffer.from(email + ":" + token, "utf8").toString("base64");
}

export async function ensureProjects(config, list, create) {
  const plan = projectPlan(config, await list());
  if (plan.some(project => project.action === "conflict")) throw new Error("Project key conflicts with the component manifest.");
  for (const project of plan) {
    if (project.action !== "create") continue;
    try {
      await create(project);
    } catch (error) {
      // Jira may have committed a POST before the response was lost. Resume only
      // after checking the key, and never resend the POST automatically.
      const current = projectPlan(config, await list()).find(item => item.key === project.key);
      if (current?.action !== "reuse") throw error;
    }
  }
  return projectPlan(config, await list());
}

export function reviewDisposition({ head, author, requiredChecks, checks, reviews }) {
  if (!/^[a-f0-9]{40}$/.test(head) || !author || requiredChecks.length === 0) return "hold";
  const independent = reviews.filter(review => review.head === head && review.reviewer &&
    review.reviewer !== author && review.authorized === true);
  const latest = new Map();
  for (const review of independent) {
    const previous = latest.get(review.reviewer);
    if (previous?.order === review.order && previous.state !== review.state) return "hold";
    if (!previous || previous.order < review.order) latest.set(review.reviewer, review);
  }
  if ([...latest.values()].some(review => review.state === "changes_requested")) return "rework";
  const relevant = checks.filter(check => check.head === head && check.authorized === true &&
    requiredChecks.includes(check.name));
  const latestChecks = new Map();
  for (const check of relevant) {
    const previous = latestChecks.get(check.name);
    if (previous?.order === check.order && previous.state !== check.state) return "hold";
    if (!previous || previous.order < check.order) latestChecks.set(check.name, check);
  }
  if ([...latestChecks.values()].some(check => check.state === "failed")) return "rework";
  return requiredChecks.every(name => latestChecks.get(name)?.state === "success") &&
    [...latest.values()].some(review => review.state === "approved") ? "acceptance-testing" : "hold";
}
