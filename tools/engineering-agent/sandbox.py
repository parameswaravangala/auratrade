"""Run tests on an approved snapshot using a trusted, preloaded Docker image.
The caller must supply a disposable dedicated Docker daemon; not a security boundary
against kernel/container escape. Never use the production daemon.
"""
import hashlib
import json
import os
import re
import subprocess
from pathlib import Path

def run_tests(snapshot, expected_hashes, image, *, enabled=False):
    if not enabled:
        raise ValueError("sandbox disabled")
    if not re.fullmatch(r"sha256:[0-9a-f]{64}",image):
        raise ValueError("require locally preloaded immutable image ID")
    root=Path(snapshot).resolve(strict=True)
    if not root.is_dir() or not isinstance(expected_hashes,dict) or not 1<=len(expected_hashes)<=50:
        raise ValueError("invalid snapshot")
    actual={}
    for path in root.iterdir():
        if path.is_symlink() or not path.is_file() or not re.fullmatch(r"[A-Za-z0-9_-]+\.py",path.name):
            raise ValueError("unexpected snapshot entry")
        if path.stat().st_size>100000:
            raise ValueError("oversize file")
        actual[path.name]=hashlib.sha256(path.read_bytes()).hexdigest()
    if actual!=expected_hashes:
        raise ValueError("snapshot hash mismatch")
    # No host environment, credentials, socket, network, or writable host mount inside container.
    # The trusted caller must keep the snapshot immutable during this invocation.
    name="aura-agent-test-"+os.urandom(12).hex()
    command=["docker","run","--name",name,"--pull=never","--rm","--network=none",
             "--read-only","--cap-drop=ALL","--security-opt=no-new-privileges",
             "--user=65534:65534","--pids-limit=64","--memory=512m","--cpus=1",
             "--tmpfs","/tmp:rw,noexec,nosuid,nodev,size=64m",
             "--mount","type=bind,source="+str(root)+",target=/src,readonly",
             "--workdir=/src","--entrypoint=python3",image,
             "-B","-m","unittest","discover","-v"]
    try:
        result=subprocess.run(command,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,timeout=120)
        return {"state":"TEST_EXIT_ONLY","exit_code":result.returncode,
                "passed":result.returncode==0,"image":image,"snapshot":actual,
                "scope":"test process exit only; independent review required"}
    finally:
        subprocess.run(["docker","rm","-f",name],stdout=subprocess.DEVNULL,
                       stderr=subprocess.DEVNULL,timeout=15,check=False)
