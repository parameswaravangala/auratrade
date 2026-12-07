"""Read-only source repository; disposable clone for merge conflict inspection."""
import os
import re
import subprocess
import tempfile
from pathlib import Path
from conflict_policy import resolution_plan

def inspect(repo, head, target, attempt=1):
    if any(not isinstance(x,str) or not re.fullmatch(r"[0-9a-f]{40}",x) for x in (head,target)):
        raise ValueError("pinned commits required")
    env={"PATH":os.defpath,"GIT_CONFIG_NOSYSTEM":"1","GIT_CONFIG_GLOBAL":os.devnull,
         "GIT_TERMINAL_PROMPT":"0","GIT_NO_REPLACE_OBJECTS":"1"}
    if os.name=="nt" and "SystemRoot" in os.environ:
        env["SystemRoot"]=os.environ["SystemRoot"]
    def git(cwd,*args,check=True):
        return subprocess.run(["git","-c","core.hooksPath="+os.devnull,"-C",str(cwd),*args],
            env=env,stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=60,check=check)
    with tempfile.TemporaryDirectory() as tmp:
        git(tmp,"clone","--no-local","--no-checkout","--",str(Path(repo).resolve()),"repo")
        clone=Path(tmp)/"repo"
        bases=git(clone,"merge-base","--all",head,target).stdout.decode().splitlines()
        if len(bases)!=1:
            return {"state":"ESCALATE","authorized":False,"reason":"ambiguous merge base"}
        git(clone,"checkout","--detach",head)
        merged=git(clone,"-c","user.name=Engineering Agent","-c","user.email=agent@example.invalid",
                   "merge","--no-commit","--no-ff",target,check=False)
        entries=git(clone,"ls-files","-u","-z").stdout.split(b"\0")
        stages={}
        for entry in filter(None,entries):
            meta,path=entry.split(b"\t",1)
            mode,blob,stage=meta.decode().split()
            path=path.decode("utf-8")
            if mode!="100644":
                return {"state":"ESCALATE","authorized":False,"reason":"unsupported mode"}
            stages.setdefault(path,{})[stage]=blob
        if not stages:
            if merged.returncode:
                raise ValueError("merge inspection failed")
            return {"state":"NO_CONFLICTS","authorized":False}
        policy=resolution_plan(bases[0],head,target,list(stages),attempt)
        if policy["state"]=="ESCALATE":
            return policy
        files={}
        for path,versions in stages.items():
            if set(versions)!={"1","2","3"}:
                return {"state":"ESCALATE","authorized":False,"reason":"non-content conflict"}
            files[path]={}
            for stage,name in (("1","base"),("2","head"),("3","target")):
                blob=versions[stage]
                if int(git(clone,"cat-file","-s",blob).stdout)>12000:
                    return {"state":"ESCALATE","authorized":False,"reason":"source size"}
                files[path][name]=git(clone,"cat-file","blob",blob).stdout.decode("utf-8")
        return {"state":"CONFLICTS_DETECTED","authorized":False,"policy":policy,"files":files}
