"""Evidence consistency checks, not attestation or publication authorization."""
import hashlib
import json
import re

def digest(value):
    return hashlib.sha256(json.dumps(value,sort_keys=True,separators=(",",":"),allow_nan=False).encode()).hexdigest()

def bind(staged, expected_snapshot, tested, advisory):
    if staged.get("state")!="REVIEW_ONLY" or staged.get("applied") is not False:
        raise ValueError("invalid staged patch")
    commit=staged["commit"]
    patch=staged["patch"]
    patch_hash=hashlib.sha256(patch.encode()).hexdigest()
    if not re.fullmatch(r"[0-9a-f]{40}",commit) or patch_hash!=staged["patch_sha256"]:
        raise ValueError("patch provenance mismatch")
    if not isinstance(expected_snapshot,dict) or not 1<=len(expected_snapshot)<=50:
        raise ValueError("invalid expected snapshot")
    for path,h in expected_snapshot.items():
        if not re.fullmatch(r"[A-Za-z0-9_-]+\.py",path) or not re.fullmatch(r"[0-9a-f]{64}",h):
            raise ValueError("invalid manifest entry")
    if tested.get("state")!="TEST_EXIT_ONLY" or tested.get("passed") is not True or tested.get("exit_code")!=0 or tested.get("snapshot")!=expected_snapshot:
        raise ValueError("test evidence mismatch")
    if advisory.get("state")!="ADVISORY_ONLY" or advisory.get("authorized") is not False:
        raise ValueError("invalid advisory")
    result=advisory["review"]
    if result.get("patch_sha256")!=patch_hash or result.get("verdict")!="approve":
        raise ValueError("review rejected or mismatched")
    from reviewer import CRITERIA
    if result.get("checks")!=dict.fromkeys(CRITERIA,"pass") or result.get("findings")!=[]:
        raise ValueError("review criteria not satisfied")
    if advisory.get("evidence_sha256")!=hashlib.sha256(json.dumps(tested,sort_keys=True).encode()).hexdigest():
        raise ValueError("review did not reference test evidence")
    record={"commit":commit,"patch_sha256":patch_hash,"snapshot_sha256":digest(expected_snapshot),
            "test_sha256":digest(tested),"review_sha256":digest(advisory)}
    return {"state":"CONSISTENCY_CHECKED","authorized":False,"record":record,"record_sha256":digest(record),
            "limitation":"trusted caller must independently derive snapshot from patch and authenticate execution and reviewer"}
