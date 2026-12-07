"""Draft publication contract. Backend must verify remote state and enforce CAS."""
import re
from evidence import digest

REPO="parameswaravangala/auratrade"

def publish(backend, result, issue, approvals, *, enabled=False):
    if not enabled or not re.fullmatch(r"AT-[1-9][0-9]*",issue):
        raise ValueError("publication disabled or invalid issue")
    if result.get("state")!="READY_FOR_HUMAN_REVIEW" or result.get("authorized") is not False:
        raise ValueError("review evidence required")
    evidence=result["evidence"]
    record=evidence["record"]
    key=digest(record)
    if evidence.get("state")!="CONSISTENCY_CHECKED" or evidence.get("record_sha256")!=key:
        raise ValueError("invalid evidence")
    approval=approvals.get(key)
    if approval!={"issue":issue,"repository":REPO,"base":"main"}:
        raise ValueError("independent publication approval required")
    from evidence import bind
    verified=bind(result["staged"],result["test"]["snapshot"],result["test"],result["review"])
    if verified["record_sha256"]!=key:
        raise ValueError("evidence changed")
    branch="engineering-agent/"+issue.lower()+"-"+key[:20]
    # Backend is a trusted capability, not a model or queue-supplied object.
    # It must atomically verify base, apply exact patch, verify resulting tree,
    # and create or recover one draft PR for this deterministic branch.
    response=backend.ensure_draft(repository=REPO,base="main",branch=branch,
        commit=record["commit"],patch=result["staged"]["patch"],
        patch_sha256=record["patch_sha256"],evidence_sha256=key,issue=issue)
    if not isinstance(response,dict) or response.get("draft") is not True or response.get("branch")!=branch or response.get("evidence_sha256")!=key:
        raise ValueError("publication readback mismatch")
    return {"state":"DRAFT_REPORTED","authorized":False,"branch":branch,"evidence_sha256":key,"remote":response}
