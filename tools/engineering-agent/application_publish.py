"""Publish only a separately approved, reproducible application evaluation."""
import re
from evidence import digest
from stage_change import stage
from application_snapshot import snapshot
from publisher import REPO

def publish(backend,repo,raw,commit,allowed,proposal_digest,result,issue,approvals,*,enabled=False):
    if not enabled or not re.fullmatch(r"AT-[1-9][0-9]*",issue):
        raise ValueError("publication disabled")
    if result.get("state")!="APPLICATION_ADVISORY_READY" or result.get("authorized") is not False:
        raise ValueError("application review required")
    record=result["record"]
    key=digest(record)
    if result.get("record_sha256")!=key or approvals.get(key)!={"issue":issue,"repository":REPO,"base":"main"}:
        raise ValueError("separate publication approval required")
    build=result["build"]
    review=result["review"]
    if record.get("commit")!=commit or record.get("proposal_sha256")!=proposal_digest or record.get("build_sha256")!=digest(build) or result.get("review_sha256")!=digest(review):
        raise ValueError("evidence mismatch")
    if build.get("state")!="APPLICATION_BUILD_EXIT_ONLY" or build.get("passed") is not True or not build.get("results") or any(x.get("exit_code")!=0 for x in build["results"]):
        raise ValueError("build not passed")
    if review!={"record_sha256":key,"verdict":"approve","findings":[]}:
        raise ValueError("review not accepted")
    with snapshot(repo,raw,commit,allowed,proposal_digest) as (_,manifest,proposal):
        if manifest!=build.get("manifest") or digest(manifest)!=record.get("manifest_sha256"):
            raise ValueError("evaluated snapshot mismatch")
        staged=stage(repo,raw,commit,allowed,proposal_digest)
    branch="engineering-agent/"+issue.lower()+"-"+key[:20]
    remote=backend.ensure_draft(repository=REPO,base="main",branch=branch,commit=commit,
        patch=staged["patch"],patch_sha256=staged["patch_sha256"],evidence_sha256=key,issue=issue)
    if remote.get("draft") is not True or remote.get("branch")!=branch or remote.get("evidence_sha256")!=key:
        raise ValueError("publication readback mismatch")
    return {"state":"DRAFT_REPORTED","authorized":False,"remote":remote,"evidence_sha256":key}
