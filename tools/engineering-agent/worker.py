"""Supervised read-only executor with opt-in inert local AI planning."""
import argparse
import json
import os
import re
from source_scope import proposal_path
import signal
import subprocess
import threading
import time
from pathlib import Path, PurePosixPath

from queue_runtime import Queue
from planner import PlanningInput, plan
from local_provider import LocalOllama
from generator import generate
from evaluation_job import execute_evaluation
from application_evaluation import evaluate as evaluate_application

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

def planning_evidence(repo, commit, requirement):
    inventory=inspect_repo(repo,{"kind":"repo_inspect","commit":commit})
    env={"PATH":os.defpath,"GIT_CONFIG_NOSYSTEM":"1","GIT_CONFIG_GLOBAL":os.devnull,
         "GIT_NO_REPLACE_OBJECTS":"1","GIT_TERMINAL_PROMPT":"0"}
    if os.name=="nt" and "SystemRoot" in os.environ:
        env["SystemRoot"]=os.environ["SystemRoot"]
    def git(*args):
        return subprocess.run(["git","-C",str(repo),*args],env=env,check=True,
                              stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,timeout=30).stdout
    paths=git("ls-tree","-r","--name-only","-z",commit).decode("utf-8").split("\0")
    paths=[p for p in paths if p]
    words=set(re.findall(r"[a-z]{4,}",requirement.lower()))-{"with","from","that","this","into","identify","improvement"}
    groups=[
        [p for p in paths if p.startswith(".github/workflows/") and p.endswith((".yml",".yaml"))],
        [p for p in paths if p.rsplit("/",1)[-1] in {"pom.xml","package.json","build.gradle","build.gradle.kts"}],
        [p for p in paths if p.startswith("docs/adr/") and p.endswith(".md")],
        [p for p in paths if p.endswith((".java",".ts",".tsx",".py")) and ("test" in p.lower() or "spec" in p.lower())],
        [p for p in paths if proposal_path(p)]]
    excerpts=[]
    budget=8500
    for group in groups:
        ranked=sorted(group,key=lambda p:(-sum(w in p.lower() for w in words),p))
        for p in ranked[:2]:
            if any(x["path"]==p for x in excerpts):
                continue
            size=int(git("cat-file","-s",commit+":"+p))
            if size>100000 or budget<300:
                continue
            data=git("show",commit+":"+p).decode("utf-8",errors="replace")
            excerpt=data[:min(850,budget)]
            budget-=len(excerpt)
            excerpts.append({"path":p,"excerpt":excerpt,"truncated":len(excerpt)<len(data)})
    return json.dumps({"inventory":inventory,"category_counts":[len(g) for g in groups],
                       "excerpts":excerpts,"scope":"Selected pinned excerpts only; not exhaustive. No runtime or coverage verification."},sort_keys=True)

def execute_task(repo, spec, provider=None, evaluation=None, publication=None):
    if spec.get("kind")=="publish_application":
        if publication is None or set(spec)!={"kind","commit","proposal","digest","result","issue"}:
            raise ValueError("publication disabled or invalid")
        approval=publication["proposals"].get(spec["digest"])
        if not isinstance(approval,dict) or approval.get("commit")!=spec["commit"]:
            raise ValueError("proposal approval missing")
        from application_publish import publish
        return publish(publication["backend"],repo,spec["proposal"],spec["commit"],approval["allowed"],
                       spec["digest"],spec["result"],spec["issue"],publication["approvals"],enabled=True)
    if spec.get("kind") == "evaluate_application":
        if evaluation is None or set(spec)!={"kind","commit","proposal","digest"}:
            raise ValueError("application evaluation disabled or invalid")
        approval=evaluation["approvals"].get(spec["digest"])
        if not isinstance(approval,dict) or set(approval)!={"commit","allowed","profile","root","image"} or approval["commit"]!=spec["commit"]:
            raise ValueError("application approval missing")
        return evaluate_application(repo,spec["proposal"],spec["commit"],approval["allowed"],
                                    spec["digest"],approval["profile"],approval["root"],
                                    approval["image"],evaluation["reviewer"],enabled=True)
    if spec.get('kind') == 'evaluate_proposal':
        if evaluation is None:
            raise ValueError('evaluation disabled')
        return execute_evaluation(repo,spec,evaluation['approvals'],evaluation['image'],evaluation['reviewer'],enabled=True)
    if spec.get("kind") == "code_proposal":
        if provider is None or set(spec)!={"kind","commit","requirement","paths"}:
            raise ValueError("code proposal disabled or invalid")
        commit=spec["commit"]
        inspect_repo(repo,{"kind":"repo_inspect","commit":commit})
        paths=spec["paths"]
        if not isinstance(paths,list) or not 1<=len(paths)<=5 or any(not isinstance(p,str) or not proposal_path(p) for p in paths) or len(set(paths))!=len(paths):
            raise ValueError("invalid source scope")
        env={"PATH":os.defpath,"GIT_CONFIG_NOSYSTEM":"1","GIT_CONFIG_GLOBAL":os.devnull,
             "GIT_NO_REPLACE_OBJECTS":"1","GIT_TERMINAL_PROMPT":"0"}
        if os.name=="nt" and "SystemRoot" in os.environ:
            env["SystemRoot"]=os.environ["SystemRoot"]
        sources={}
        for path in paths:
            def git(*args):
                return subprocess.run(["git","-C",str(repo),*args],env=env,check=True,
                                      stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,timeout=15).stdout
            tree=git("ls-tree",commit,"--",path).decode().strip()
            if not tree.startswith("100644 blob ") or tree.split("\t",1)[-1]!=path:
                raise ValueError("invalid source mode")
            data=git("show",commit+":"+path)
            if len(data)>20000:
                raise ValueError("source size limit")
            sources[path]=data.decode("utf-8")
        return generate(provider,commit,spec["requirement"],sources)
    if spec.get("kind") == "repo_inspect":
        return inspect_repo(repo, spec)
    if spec.get("kind") != "engineering_plan" or set(spec) != {"kind","issue","commit","requirement"}:
        raise ValueError("unsupported task specification")
    if provider is None:
        raise ValueError("planning provider disabled")
    evidence = planning_evidence(repo,spec["commit"],spec["requirement"])
    request = PlanningInput(spec["issue"],spec["commit"],spec["requirement"],evidence)
    return plan(provider,request)

def run_once(db, repo, lease=120, heartbeat=20, provider=None, evaluation=None, publication=None):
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
            result = execute_task(repo, spec, provider, evaluation, publication)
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
    p.add_argument("--enable-local-planning", action="store_true")
    p.add_argument("--model", default=os.environ.get("OLLAMA_MODEL","llama3.2:3b"))
    p.add_argument("--inference-timeout", type=int, default=180)
    p.add_argument("--ollama-port", type=int, default=11434)
    p.add_argument("--evaluation-approvals", type=Path)
    p.add_argument("--sandbox-image")
    p.add_argument("--reviewer-model")
    p.add_argument("--reviewer-port", type=int, default=11434)
    p.add_argument("--jira-authorized", type=Path)
    p.add_argument("--jira-poll-seconds", type=int, default=300)
    p.add_argument("--publication-approvals", type=Path)
    p.add_argument("--poll-seconds", type=float, default=5)
    a = p.parse_args()
    if a.poll_seconds <= 0:
        p.error("poll interval must be positive")
    provider = LocalOllama(a.model,a.ollama_port,timeout=a.inference_timeout) if a.enable_local_planning else None
    evaluation = None
    if any((a.evaluation_approvals,a.sandbox_image,a.reviewer_model)):
        if not all((a.evaluation_approvals,a.sandbox_image,a.reviewer_model)):
            p.error("evaluation requires trusted approval file, immutable image and reviewer")
        if not re.fullmatch(r"sha256:[0-9a-f]{64}",a.sandbox_image):
            p.error("immutable sandbox image required")
        if a.evaluation_approvals.stat().st_size > 1000000:
            p.error("approval file too large")
        approvals=json.loads(a.evaluation_approvals.read_text(encoding="utf-8"))
        if not isinstance(approvals,dict):
            p.error("invalid approval registry")
        evaluation={"approvals":approvals,"image":a.sandbox_image,
                    "reviewer":LocalOllama(a.reviewer_model,a.reviewer_port,timeout=a.inference_timeout)}
    publication = None
    if a.publication_approvals:
        from github_backend import GitHubBackend
        if evaluation is None or not os.environ.get("AURA_GITHUB_TOKEN"):
            p.error("publication requires evaluation configuration and scoped GitHub token")
        if a.publication_approvals.stat().st_size > 1000000:
            p.error("publication registry too large")
        from planner import unique_object
        registry=json.loads(a.publication_approvals.read_text(encoding="utf-8"),object_pairs_hook=unique_object)
        if not isinstance(registry,dict):
            p.error("invalid publication registry")
        publication={"backend":GitHubBackend(a.repo.resolve(),os.environ["AURA_GITHUB_TOKEN"]),
                     "proposals":evaluation["approvals"],"approvals":registry}
    stop = threading.Event()
    for sig in (signal.SIGINT, signal.SIGTERM):
        signal.signal(sig, lambda *_: stop.set())
    from lifecycle import reconcile
    planning=None
    next_intake=0
    if a.jira_authorized:
        from jira_intake import intake,get_issue
        from planner import unique_object
        email,token=os.environ.get("AURA_JIRA_EMAIL"),os.environ.get("AURA_JIRA_TOKEN")
        if not email or not token or provider is None or a.jira_poll_seconds<60:
            p.error("Jira intake requires credentials, enabled planning and interval >=60 seconds")
        if a.jira_authorized.stat().st_size>1000000:
            p.error("Jira registry too large")
        planning=json.loads(a.jira_authorized.read_text(encoding="utf-8"),object_pairs_hook=unique_object)
        if not isinstance(planning,dict) or len(planning)>100:
            p.error("invalid Jira registry")
    while not stop.is_set():
        if planning is not None and time.monotonic()>=next_intake:
            q=Queue(a.db)
            try:
                report=intake(q,planning,lambda key:get_issue(key,email,token))
                print(json.dumps({"jira_intake":report}),flush=True)
            finally:
                q.close()
            next_intake=time.monotonic()+a.jira_poll_seconds
        reconcile(a.db,evaluation,publication,planning)
        worked = run_once(a.db, a.repo.resolve(),provider=provider,evaluation=evaluation,publication=publication)
        if a.once:
            break
        if not worked:
            stop.wait(a.poll_seconds)

if __name__ == "__main__":
    main()
