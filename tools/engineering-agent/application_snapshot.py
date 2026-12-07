"""Disposable application snapshot from pinned regular Git blobs, no checkout hooks."""
import hashlib
import os
import subprocess
import tempfile
from contextlib import contextmanager
from pathlib import Path, PurePosixPath
from change_proposal import validate_change

@contextmanager
def snapshot(repo,raw,commit,allowed,approved_digest):
    proposal=validate_change(raw,commit,allowed)
    if proposal["sha256"]!=approved_digest:
        raise ValueError("approval mismatch")
    replacements={x["path"]:x for x in proposal["proposal"]["files"]}
    if any(p.startswith("tools/engineering-agent/") for p in replacements):
        raise ValueError("application profile cannot modify agent controls")
    env={"PATH":os.defpath,"GIT_CONFIG_NOSYSTEM":"1","GIT_CONFIG_GLOBAL":os.devnull,"GIT_NO_REPLACE_OBJECTS":"1","GIT_TERMINAL_PROMPT":"0"}
    if os.name=="nt" and "SystemRoot" in os.environ:
        env["SystemRoot"]=os.environ["SystemRoot"]
    def git(*args):
        return subprocess.run(["git","-C",str(repo),*args],env=env,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,check=True,timeout=30).stdout
    if git("rev-parse","--verify",commit+"^{commit}").decode().strip()!=commit:
        raise ValueError("commit mismatch")
    entries=git("ls-tree","-r","-z",commit).split(b"\0")
    if len(entries)>10001:
        raise ValueError("file limit")
    with tempfile.TemporaryDirectory() as tmp:
        root=Path(tmp)
        manifest={}
        total=0
        for entry in filter(None,entries):
            meta,name=entry.split(b"\t",1)
            mode,kind,blob=meta.decode().split()
            path=name.decode("utf-8")
            parts=path.split("/")
            if any(p in ("",".","..",".git") or "\\" in p or ":" in p or any(ord(c)<32 for c in p) for p in parts):
                raise ValueError("unsafe path")
            if mode not in ("100644","100755") or kind!="blob":
                raise ValueError("unsupported tree entry")
            size=int(git("cat-file","-s",blob))
            if size>10_000_000 or total+size>100_000_000:
                raise ValueError("snapshot size limit")
            data=git("cat-file","blob",blob)
            if path in replacements:
                change=replacements.pop(path)
                if hashlib.sha256(data).hexdigest()!=change["before_sha256"]:
                    raise ValueError("source changed")
                data=change["content"].encode()
            total+=len(data)
            if total>100_000_000:
                raise ValueError("snapshot size limit")
            dest=root.joinpath(*parts)
            dest.parent.mkdir(parents=True,exist_ok=True)
            with dest.open("xb") as out:
                out.write(data)
            dest.chmod(0o755 if mode=="100755" else 0o644)
            manifest[path]=hashlib.sha256(data).hexdigest()
        if replacements or not manifest:
            raise ValueError("incomplete snapshot")
        root.chmod(0o755)
        yield root,manifest,proposal
