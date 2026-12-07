"""Opt-in live smoke: publish a harmless comment twice; never merge."""
import argparse
import difflib
import hashlib
import json
import os
import subprocess
from pathlib import Path
from github_backend import GitHubBackend, REPO
from source_scope import proposal_path

def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--execute",action="store_true")
    p.add_argument("--repo",default="../..")
    args=p.parse_args()
    if not args.execute:
        p.error("explicit --execute required; creates a remote draft PR")
    repo=Path(args.repo).resolve()
    backend=GitHubBackend(repo,os.environ["AURA_GITHUB_TOKEN"])
    commit=backend.api("GET","/git/ref/heads/main")["object"]["sha"]
    def git(*args):
        return subprocess.check_output(["git","-C",str(repo),*args],timeout=30)
    paths=git("ls-tree","-r","--name-only","-z",commit).decode().split("\0")
    candidates=sorted((p for p in paths if proposal_path(p) and p.endswith((".java",".ts",".tsx",".js",".jsx"))),key=lambda p: ("/src/test/" not in p and ".test." not in p and ".spec." not in p,p))
    for path in candidates:
        original=git("show",commit+":"+path)
        if 0<len(original)<16000 and original.endswith(b"\n") and b"\r" not in original and git("ls-tree",commit,"--",path).startswith(b"100644 blob "):
            break
    else:
        raise ValueError("no suitable regular application source")
    before=original.decode("utf-8")
    after=before+"// AT-32 draft-only publication smoke test. Do not merge.\n"
    patch="".join(difflib.unified_diff(before.splitlines(True),after.splitlines(True),fromfile="a/"+path,tofile="b/"+path))
    evidence=digest("draft-only-smoke:"+commit+":"+digest(patch))
    branch="engineering-agent/at-32-"+evidence[:20]
    params=dict(repository=REPO,base="main",branch=branch,commit=commit,patch=patch,patch_sha256=digest(patch),evidence_sha256=evidence,issue="AT-32")
    first=backend.ensure_draft(**params)
    second=backend.ensure_draft(**params)
    if first!=second:
        raise RuntimeError("duplicate prevention failed")
    print(json.dumps({"status":"PASS","scope":"draft publication only; not acceptance for merge","pr":first,"path":path,"duplicate_prevention":True},indent=2))

if __name__=="__main__":
    main()
