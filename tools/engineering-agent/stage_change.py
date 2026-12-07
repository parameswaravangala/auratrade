"""Create review-only unified diffs from verified Git blobs; never apply or execute."""
import difflib
import hashlib
import json
import os
import subprocess
from change_proposal import validate_change

def stage(repo, raw, commit, allowed, approved_digest):
    validated = validate_change(raw, commit, allowed)
    if validated["sha256"] != approved_digest:
        raise ValueError("proposal digest not approved")
    env = {"PATH":os.defpath,"GIT_CONFIG_NOSYSTEM":"1","GIT_CONFIG_GLOBAL":os.devnull,
           "GIT_NO_REPLACE_OBJECTS":"1","GIT_OPTIONAL_LOCKS":"0","GIT_TERMINAL_PROMPT":"0"}
    if os.name == "nt" and "SystemRoot" in os.environ:
        env["SystemRoot"] = os.environ["SystemRoot"]
    def git(*args):
        return subprocess.run(["git","-C",str(repo),*args],env=env,check=True,
                              stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,timeout=15).stdout
    if git("rev-parse","--verify",commit+"^{commit}").decode().strip()!=commit:
        raise ValueError("base commit mismatch")
    diffs=[]
    for entry in validated["proposal"]["files"]:
        path=entry["path"]
        tree=git("ls-tree",commit,"--",path).decode().strip()
        if not tree.startswith("100644 blob ") or tree.split("\t",1)[-1]!=path:
            raise ValueError("not an existing regular non-executable file")
        blob=git("show",commit+":"+path)
        if len(blob)>20000 or hashlib.sha256(blob).hexdigest()!=entry["before_sha256"]:
            raise ValueError("base blob mismatch")
        before=blob.decode("utf-8")
        after=entry["content"]
        if before==after or not before.endswith("\n") or not after.endswith("\n"):
            raise ValueError("require changed newline-terminated content")
        diffs.extend(difflib.unified_diff(before.splitlines(keepends=True),after.splitlines(keepends=True),
                                         fromfile="a/"+path,tofile="b/"+path))
    patch="".join(diffs)
    return {"state":"REVIEW_ONLY","commit":commit,"proposal_sha256":approved_digest,
            "patch_sha256":hashlib.sha256(patch.encode()).hexdigest(),"patch":patch,
            "applied":False,"executed":False}
