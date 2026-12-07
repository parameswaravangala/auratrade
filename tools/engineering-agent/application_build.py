"""Trusted disposable daemon only; no host credentials or production services."""
import hashlib
import re
import subprocess
import uuid
from pathlib import Path
from build_profiles import commands

def run(snapshot, profile, root, image, *, enabled=False):
    if not enabled or not isinstance(image,str) or not re.fullmatch(r"sha256:[0-9a-f]{64}",image):
        raise ValueError("build disabled or image not pinned")
    plan=commands(profile,root)
    source=Path(snapshot).resolve(strict=True)
    if not source.is_dir() or "," in str(source):
        raise ValueError("invalid snapshot")
    manifest={}
    total=0
    for p in source.rglob("*"):
        if p.is_symlink() or not (p.is_file() or p.is_dir()):
            raise ValueError("unsupported snapshot entry")
        if p.is_file():
            total+=p.stat().st_size
            if total>100_000_000 or len(manifest)>=10000:
                raise ValueError("snapshot limit")
            manifest[p.relative_to(source).as_posix()]=hashlib.sha256(p.read_bytes()).hexdigest()
    if not manifest or not (source/plan["root"]).is_dir():
        raise ValueError("invalid project")
    results=[]
    for command in plan["commands"]:
        name="aura-build-"+uuid.uuid4().hex
        args=["docker","run","--name",name,"--rm","--pull=never","--network=none",
              "--read-only","--cap-drop=ALL","--security-opt=no-new-privileges",
              "--user=65534:65534","--pids-limit=256","--memory=4g","--cpus=2",
              "--tmpfs","/tmp:rw,nosuid,nodev,size=2g,mode=1777",
              "--mount","type=bind,source="+str(source)+",target=/src,readonly",
              "--entrypoint","/bin/sh",image,"-c",
              'set -eu; mkdir /tmp/work; cp -R /src/. /tmp/work/; cd "/tmp/work/$1"; shift; exec "$@"',
              "build",plan["root"],*command]
        try:
            result=subprocess.run(args,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,timeout=600,check=False)
            results.append({"command":command,"exit_code":result.returncode})
        finally:
            subprocess.run(["docker","rm","-f",name],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,timeout=15,check=False)
        if result.returncode:
            break
    return {"state":"APPLICATION_BUILD_EXIT_ONLY","passed":len(results)==len(plan["commands"]) and all(x["exit_code"]==0 for x in results),
            "profile":profile,"image":image,"manifest":manifest,"results":results}
