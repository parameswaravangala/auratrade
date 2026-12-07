"""Build a private disposable Python test snapshot; never touch the working tree."""
import hashlib
import os
import re
import subprocess
import tempfile
from contextlib import contextmanager
from pathlib import Path
from change_proposal import validate_change
from stage_change import stage

@contextmanager
def snapshot(repo, raw, commit, allowed, approved_digest):
    staged=stage(repo,raw,commit,allowed,approved_digest)
    proposal=validate_change(raw,commit,allowed)["proposal"]
    replacements={x["path"]:x["content"].encode() for x in proposal["files"]}
    env={"PATH":os.defpath,"GIT_CONFIG_NOSYSTEM":"1","GIT_CONFIG_GLOBAL":os.devnull,
         "GIT_NO_REPLACE_OBJECTS":"1","GIT_OPTIONAL_LOCKS":"0","GIT_TERMINAL_PROMPT":"0"}
    if os.name=="nt" and "SystemRoot" in os.environ:
        env["SystemRoot"]=os.environ["SystemRoot"]
    def git(*args):
        return subprocess.run(["git","-C",str(repo),*args],env=env,check=True,
                              stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,timeout=15).stdout
    entries=git("ls-tree","-r","-z",commit,"--","tools/engineering-agent").split(b"\0")
    manifest={}
    with tempfile.TemporaryDirectory(prefix="aura-agent-snapshot-") as tmp:
        root=Path(tmp)
        for entry in filter(None,entries):
            meta,path=entry.decode("utf-8").split("\t",1)
            if not re.fullmatch(r"tools/engineering-agent/[A-Za-z0-9_-]+\.py",path):
                continue
            if not meta.startswith("100644 blob "):
                raise ValueError("unsafe source mode")
            name=path.rsplit("/",1)[-1]
            data=replacements.pop(path) if path in replacements else git("show",commit+":"+path)
            if len(data)>100000 or len(manifest)>=50:
                raise ValueError("snapshot limit")
            target=root/name
            target.write_bytes(data)
            target.chmod(0o444)
            manifest[name]=hashlib.sha256(data).hexdigest()
        if replacements or not manifest or not any(x.startswith("test_") for x in manifest):
            raise ValueError("incomplete snapshot")
        # Parent permissions must be configured by the dedicated sandbox operator.
        root.chmod(0o755)
        try:
            yield root,manifest,staged
        finally:
            root.chmod(0o700)
            for path in root.iterdir():
                path.chmod(0o600)
