"""Read-only Jira intake for explicitly allowlisted, pinned repository audits."""
import argparse
import base64
import json
import os
import re
import urllib.request
from queue_runtime import Queue

SITE = "https://parameswara-vangala.atlassian.net"
MAX_RESPONSE = 1024 * 1024
PRIORITIES = {"Highest":100, "High":80, "Medium":50, "Low":20, "Lowest":10}

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None

def get_issue(key, email, token):
    if not re.fullmatch(r"AT-[1-9][0-9]*", key):
        raise ValueError("invalid issue key")
    auth = base64.b64encode((email + ":" + token).encode()).decode()
    req = urllib.request.Request(
        SITE + "/rest/api/3/issue/" + key + "?fields=status,labels,priority",
        headers={"Authorization":"Basic " + auth, "Accept":"application/json"})
    with urllib.request.build_opener(NoRedirect()).open(req, timeout=20) as response:
        raw = response.read(MAX_RESPONSE + 1)
    if len(raw) > MAX_RESPONSE:
        raise ValueError("oversize Jira response")
    return json.loads(raw)

def intake(queue, authorized, fetch):
    result = {"enqueued":[], "existing":[], "ineligible":[], "failed":[]}
    for key, commit in sorted(authorized.items()):
        if not re.fullmatch(r"AT-[1-9][0-9]*",key) or not isinstance(commit,str) or not re.fullmatch(r"[0-9a-f]{40}",commit):
            raise ValueError("invalid locally authorized job")
        try:
            issue = fetch(key)
            fields = issue["fields"]
            if (issue["key"] != key or fields["status"]["statusCategory"]["key"] != "new"
                    or "engineering-agent-readonly" not in fields["labels"]):
                result["ineligible"].append(key)
                continue
            priority = PRIORITIES.get((fields.get("priority") or {}).get("name"), 0)
            job_id = "jira:" + key + ":repo_inspect:" + commit
            spec = json.dumps({"kind":"repo_inspect","commit":commit},sort_keys=True)
            # Jira priority can change; initial priority remains immutable for deduplication.
            existing = next((r for r in queue.status() if r["id"] == job_id), None)
            if existing:
                result["existing"].append(key)
            else:
                if queue.enqueue(job_id,spec,priority):
                    result["enqueued"].append(key)
                else:
                    result["existing"].append(key)
        except Exception as exc:
            result["failed"].append({"key":key,"error":type(exc).__name__})
    return result

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--db", required=True)
    p.add_argument("--authorized", required=True, help="Local JSON mapping of Jira issue keys to full commit SHAs")
    a = p.parse_args()
    with open(a.authorized,encoding="utf-8") as f:
        authorized = json.load(f)
    if not isinstance(authorized,dict) or len(authorized)>100:
        p.error("authorize at most 100 issues")
    email, token = os.environ.get("AURA_JIRA_EMAIL"), os.environ.get("AURA_JIRA_TOKEN")
    if not email or not token:
        p.error("Jira credentials missing; use a read-only service identity")
    queue = Queue(a.db)
    try:
        result = intake(queue,authorized,lambda key:get_issue(key,email,token))
        print(json.dumps(result))
        return 1 if result["failed"] else 0
    finally:
        queue.close()

if __name__ == "__main__":
    raise SystemExit(main())
