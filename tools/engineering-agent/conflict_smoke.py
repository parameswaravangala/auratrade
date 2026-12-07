"""Opt-in disposable remote conflict test; never changes main or merges a PR."""
import argparse
import json
import os
import subprocess
import tempfile
import uuid
from pathlib import Path
from github_backend import GitHubBackend, REPO
from local_provider import LocalOllama
from conflict_resolver import propose

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--execute",action="store_true")
    parser.add_argument("--model",default=os.environ.get("AURA_CONFLICT_MODEL","qwen2.5-coder:7b"))
    args=parser.parse_args()
    if not args.execute:
        parser.error("explicit --execute required")
    backend=GitHubBackend("../..",os.environ["AURA_GITHUB_TOKEN"])
    base=backend.api("GET","/git/ref/heads/main")["object"]["sha"]
    prefix="engineering-agent/conflict-smoke-"+uuid.uuid4().hex[:12]
    path="engineering-conflict-smoke.txt"
    def commit(parent,content,parents=None):
        import base64
        tree=backend.api("GET","/git/commits/"+parent)["tree"]["sha"]
        blob=backend.api("POST","/git/blobs",{"content":base64.b64encode(content.encode()).decode(),"encoding":"base64"})["sha"]
        tree=backend.api("POST","/git/trees",{"base_tree":tree,"tree":[{"path":path,"mode":"100644","type":"blob","sha":blob}]})["sha"]
        return backend.api("POST","/git/commits",{"message":"AT-32 disposable conflict smoke; do not merge","tree":tree,"parents":parents or [parent]})["sha"]
    original="alpha=0; beta=0\n"
    left="alpha=1; beta=0\n"
    right="alpha=0; beta=2\n"
    ancestor=commit(base,original)
    head=commit(ancestor,left)
    target=commit(ancestor,right)
    for suffix,sha in (("-head",head),("-target",target)):
        backend.api("POST","/git/refs",{"ref":"refs/heads/"+prefix+suffix,"sha":sha})
    print(json.dumps({"head_branch":prefix+"-head","target_branch":prefix+"-target"},indent=2),flush=True)
    # Confirm an actual three-way content conflict using Git, not an assumed conflict.
    with tempfile.TemporaryDirectory() as tmp:
        root=Path(tmp)
        def git(*args,check=True):
            return subprocess.run(["git","-C",str(root),*args],check=check,stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=120)
        git("init")
        git("remote","add","origin","https://github.com/"+REPO+".git")
        git("fetch","--depth=3","origin","refs/heads/"+prefix+"-head","refs/heads/"+prefix+"-target")
        git("checkout","--detach",head)
        result=git("-c","user.name=Smoke","-c","user.email=smoke@example.invalid","merge","--no-commit","--no-ff",target,check=False)
        if result.returncode==0 or not git("ls-files","-u").stdout:
            raise RuntimeError("expected real conflict")
    proposal=propose(LocalOllama(args.model),ancestor,head,target,{path:{"base":original,"head":left,"target":right}})
    if proposal.get("state")!="RESOLUTION_PROPOSAL_ONLY":
        raise RuntimeError("model abstained")
    resolved=proposal["proposal"]["files"][path]
    if resolved!="alpha=1; beta=2\n":
        raise RuntimeError("resolution failed deterministic acceptance: "+repr(resolved))
    candidate=commit(head,resolved,[head,target])
    ref="/git/refs/heads/"+prefix+"-head"
    if backend.api("GET","/git/ref/heads/"+prefix+"-head")["object"]["sha"]!=head:
        raise RuntimeError("head changed")
    backend.api("PATCH",ref,{"sha":candidate,"force":False})
    actual=backend.api("GET","/git/ref/heads/"+prefix+"-head")["object"]["sha"]
    if actual!=candidate:
        raise RuntimeError("remote readback mismatch")
    print(json.dumps({"status":"PASS","scope":"synthetic conflict only","branch":prefix+"-head","target_branch":prefix+"-target","resolved_head":actual,"both_intents_preserved":True,"force_push":False},indent=2))
if __name__=="__main__":
    main()
