"""Supervised, read-only executor. No arbitrary commands or model execution."""
import argparse
import json
import os
import re
import signal
import subprocess
import threading
from pathlib import Path, PurePosixPath

from queue_runtime import Queue

MAX_FILES = 100000

def inspect_repo(repo, spec):
    if set(spec) != {"kind", "commit"} or spec["kind"] != "repo_inspect":
        raise ValueError("unsupported task specification")
    commit = spec["commit"]
    if not isinstance(commit, str) or not re.fullmatch(r"[0-9a-f]{40}", commit):
        raise ValueError("require pinned 40-character commit SHA")
    # Do not inherit credentials, git config overrides or external helper settings.
    env = {"PATH": os.defpath, "GIT_CONFIG_NOSYSTEM": "1",
           "GIT_CONFIG_GLOBAL": os.devnull, "GIT_OPTIONAL_LOCKS": "0",
           "GIT_TERMINAL_PROMPT": "0", "GIT_NO_REPLACE_OBJECTS": "1"}
    if os.name == "nt" and "SystemRoot" in os.environ:
        env["SystemRoot"] = os.environ["SystemRoot"]
    def git(*args):
        return subprocess.run(["git", "-C", str(repo), *args], env=env,
                              check=True, stdout=subprocess.PIPE,
                              stderr=subprocess.DEVNULL, timeout=30).stdout
    if git("rev-parse", "--verify", commit + "^{commit}").strip().decode() != commit:
        raise ValueError("commit mismatch")
    paths = git("ls-tree", "-r", "--name-only", "-z", commit).split(b"\0")
    paths = [p for p in paths if p]
    if len(paths) > MAX_FILES:
        raise ValueError("repository file limit exceeded")
    counts = {}
    for raw in paths:
        suffix = PurePosixPath(os.fsdecode(raw)).suffix.lower() or "(none)"
        counts[suffix] = counts.get(suffix, 0) + 1
    return {"kind": "repo_inspect", "commit": commit, "tracked_files": len(paths),
            "top_extensions": sorted(counts.items(), key=lambda x: (-x[1], x[0]))[:20],
            "scope": "tree inventory only; no build or capability validation"}

def run_once(db, repo, lease=120, heartbeat=20):
    if not 0 < heartbeat < lease / 2:
        raise ValueError("heartbeat must be less than half the lease")
    q = Queue(db)
    stop = threading.Event()
    lost = threading.Event()
    thread = None
    try:
        job = q.claim(lease_seconds=lease)
        if job is None:
            return False
        jid, token = job["id"], job["lease_token"]
        def renew():
            h = None
            try:
                h = Queue(db)
                while not stop.wait(heartbeat):
                    h.heartbeat(jid, token, lease_seconds=lease)
            except Exception:
                lost.set()
            finally:
                if h:
                    h.close()
        thread = threading.Thread(target=renew, daemon=True)
        thread.start()
        try:
            spec = json.loads(job["description"])
            if not isinstance(spec, dict):
                raise ValueError("task must be an object")
            result = inspect_repo(repo, spec)
            evidence, error = json.dumps(result, sort_keys=True), None
        except Exception as exc:
            # Do not store arbitrary exception messages or leaked credentials.
            evidence, error = None, type(exc).__name__ + ": task rejected or execution failed"
        stop.set()
        thread.join()
        if lost.is_set():
            raise RuntimeError("worker lost its lease; completion withheld")
        q.finish(jid, token, evidence=evidence, error=error)
        return True
    finally:
        stop.set()
        if thread and thread.is_alive():
            thread.join()
        q.close()

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--db", required=True)
    p.add_argument("--repo", type=Path, required=True)
    p.add_argument("--once", action="store_true")
    p.add_argument("--poll-seconds", type=float, default=5)
    a = p.parse_args()
    if a.poll_seconds <= 0:
        p.error("poll interval must be positive")
    stop = threading.Event()
    for sig in (signal.SIGINT, signal.SIGTERM):
        signal.signal(sig, lambda *_: stop.set())
    while not stop.is_set():
        worked = run_once(a.db, a.repo.resolve())
        if a.once:
            break
        if not worked:
            stop.wait(a.poll_seconds)

if __name__ == "__main__":
    main()
