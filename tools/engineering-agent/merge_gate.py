"""Trusted backend contract; no direct GitHub mutation or policy bypass."""
import re

REPOSITORY="parameswaravangala/auratrade"

def squash(backend, number, head, approvals, *, enabled=False):
    if not enabled or type(number) is not int or number<1 or not isinstance(head,str) or not re.fullmatch(r"[0-9a-f]{40}",head):
        raise ValueError("merge disabled or invalid identity")
    if approvals.get((number,head))!={"repository":REPOSITORY,"base":"main","method":"squash"}:
        raise ValueError("independent merge approval required")
    state=backend.inspect(repository=REPOSITORY,number=number)
    if state.get("head")!=head or state.get("base")!="main" or state.get("draft") is not False or state.get("state")!="open":
        raise ValueError("PR identity or readiness mismatch")
    for key in ("required_checks_passed","independent_review_passed","acceptance_passed","no_blocking_threads","branch_protection_enforced","mergeable"):
        if state.get(key) is not True:
            raise ValueError("merge gate failed: "+key)
    # Backend must enforce server-side protection and expected-head compare-and-swap.
    merged=backend.squash_merge(repository=REPOSITORY,number=number,expected_head=head)
    sha=merged.get("sha")
    if merged.get("merged") is not True or not isinstance(sha,str) or not re.fullmatch(r"[0-9a-f]{40}",sha):
        raise ValueError("merge not confirmed")
    return {"state":"POST_MERGE_VALIDATION_REQUIRED","commit":sha,"pr":number}
