"""Create a local candidate tree in a trusted disposable merge workspace."""
import hashlib
import json
import os
import re
import subprocess
from pathlib import Path
from conflict_policy import resolution_plan

def apply(workspace, proposal, approved_digest, *, enabled=False):
    if not enabled or proposal.get("state")!="RESOLUTION_PROPOSAL_ONLY":
        raise ValueError("application disabled")
    payload=proposal["proposal"]
    digest=hashlib.sha256(json.dumps(payload,sort_keys=True).encode()).hexdigest()
    if digest!=approved_digest or digest!=proposal.get("sha256"):
        raise ValueError("approval mismatch")
    p=payload["policy"]
    policy=resolution_plan(p["merge_base"],p["head"],p["target"],p["paths"],p.get("attempt",1))
    if policy["state"]!="RESOLUTION_PROPOSAL_REQUIRED" or set(payload["files"])!=set(policy["paths"]):
        raise ValueError("scope mismatch")
    root=Path(workspace).resolve()
    env={"PATH":os.defpath,"GIT_CONFIG_NOSYSTEM":"1","GIT_CONFIG_GLOBAL":os.devnull,"GIT_NO_REPLACE_OBJECTS":"1","GIT_TERMINAL_PROMPT":"0"}
    if os.name=="nt" and "SystemRoot" in os.environ:
        env["SystemRoot"]=os.environ["SystemRoot"]
    def git(*args,data=None):
        return subprocess.run(["git","-c","core.hooksPath="+os.devnull,"-C",str(root),*args],input=data,stdout=subprocess.PIPE,stderr=subprocess.PIPE,env=env,timeout=30,check=True).stdout
    if git("rev-parse","HEAD").decode().strip()!=p["head"] or git("rev-parse","MERGE_HEAD").decode().strip()!=p["target"]:
        raise ValueError("merge identity mismatch")
    stages={}
    for entry in filter(None,git("ls-files","-u","-z").split(b"\0")):
        meta,path=entry.split(b"\t",1)
        mode,blob,stage=meta.decode().split()
        if mode!="100644":
            raise ValueError("unsupported mode")
        stages.setdefault(path.decode(),{})[stage]=blob
    if set(stages)!=set(policy["paths"]):
        raise ValueError("conflict scope changed")
    files={}
    for path,versions in stages.items():
        if set(versions)!={"1","2","3"}:
            raise ValueError("unsupported conflict")
        files[path]={name:git("cat-file","blob",versions[stage]).decode("utf-8") for stage,name in (("1","base"),("2","head"),("3","target"))}
    context=json.dumps({"policy":p,"files":files},sort_keys=True)
    if hashlib.sha256(context.encode()).hexdigest()!=payload["source_sha256"]:
        raise ValueError("conflicting source changed")
    for path,content in payload["files"].items():
        if not isinstance(content,str) or len(content)>20000 or "\x00" in content or any(line.startswith(("<<<<<<<","=======",">>>>>>>","|||||||")) for line in content.splitlines()):
            raise ValueError("invalid content")
        if path.endswith(".py"):
            compile(content,path,"exec")
    for path,content in payload["files"].items():
        blob=git("hash-object","-w","--stdin",data=content.encode()).decode().strip()
        git("update-index","--add","--cacheinfo","100644",blob,path)
    if git("ls-files","-u","-z"):
        raise ValueError("unresolved conflicts")
    tree=git("write-tree").decode().strip()
    return {"state":"CANDIDATE_TREE_ONLY","authorized":False,"tree":tree,"head":p["head"],"target":p["target"],"proposal_sha256":digest}
