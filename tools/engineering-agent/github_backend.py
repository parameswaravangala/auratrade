"""GitHub draft publisher. Explicit token, pinned repository, no force updates."""
import hashlib
import os
import shutil
from source_scope import proposal_path
import json
import re
import subprocess
import tempfile
import urllib.request
import urllib.error
from pathlib import Path

REPO="parameswaravangala/auratrade"
class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,*args,**kwargs):
        raise ValueError("redirect forbidden")

class GitHubBackend:
    def __init__(self,repo,token,*,acceptance=None,reviewers=()):
        if not token or any(c in token for c in "\r\n"):
            raise ValueError("token required")
        self.repo=Path(repo).resolve()
        self.token=token
        self.acceptance=acceptance or {}
        self.reviewers=frozenset(reviewers)
        self.http=urllib.request.build_opener(NoRedirect(),urllib.request.ProxyHandler({}))
    def api(self,method,path,data=None):
        req=urllib.request.Request("https://api.github.com/repos/"+REPO+path,
            data=None if data is None else json.dumps(data).encode(),method=method,
            headers={"Authorization":"Bearer "+self.token,"Accept":"application/vnd.github+json",
                     "Content-Type":"application/json","X-GitHub-Api-Version":"2022-11-28"})
        with self.http.open(req,timeout=30) as response:
            body=response.read(4_000_001)
        if len(body)>4_000_000:
            raise ValueError("response limit")
        return json.loads(body)
    def ensure_draft(self,*,repository,base,branch,commit,patch,patch_sha256,evidence_sha256,issue):
        if repository!=REPO or base!="main" or not re.fullmatch(r"AT-[1-9][0-9]*",issue) or branch!="engineering-agent/"+issue.lower()+"-"+evidence_sha256[:20]:
            raise ValueError("invalid publication identity")
        if not all(re.fullmatch(r"[0-9a-f]{64}",x) for x in (patch_sha256,evidence_sha256)) or not re.fullmatch(r"[0-9a-f]{40}",commit) or hashlib.sha256(patch.encode()).hexdigest()!=patch_sha256:
            raise ValueError("invalid patch provenance")
        if self.api("GET","/git/ref/heads/main")["object"]["sha"]!=commit:
            raise ValueError("base advanced; re-evaluate")
        with tempfile.TemporaryDirectory() as tmp:
            index=Path(tmp)/"index"
            env={"PATH":os.environ.get("PATH",os.defpath),"GIT_INDEX_FILE":str(index),"GIT_CONFIG_NOSYSTEM":"1","GIT_CONFIG_GLOBAL":os.devnull,"GIT_NO_REPLACE_OBJECTS":"1"}
            if os.name=="nt" and "SystemRoot" in os.environ:
                env["SystemRoot"]=os.environ["SystemRoot"]
            def git(*args,data=None):
                return subprocess.run([shutil.which("git") or "git","-C",str(self.repo),*args],input=data,env=env,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,check=True,timeout=30).stdout
            git("read-tree",commit)
            git("apply","--cached","--whitespace=error","-",data=patch.encode())
            paths=git("diff","--cached","--name-only","-z",commit).decode().strip("\0").split("\0")
            if not 1<=len(paths)<=5 or any(not proposal_path(p) for p in paths):
                raise ValueError("unsupported publication scope")
            import base64
            entries=[]
            for path in paths:
                original=git("ls-tree",commit,"--",path).decode().strip()
                if not original.startswith("100644 blob ") or original.split("\t",1)[-1]!=path:
                    raise ValueError("publication requires existing regular file")
                content=git("show",":"+path)
                blob=self.api("POST","/git/blobs",{"content":base64.b64encode(content).decode(),"encoding":"base64"})
                if blob["sha"]!=git("rev-parse",":"+path).decode().strip():
                    raise ValueError("blob mismatch")
                entries.append({"path":path,"mode":"100644","type":"blob","sha":blob["sha"]})
            parent=self.api("GET","/git/commits/"+commit)
            tree=self.api("POST","/git/trees",{"base_tree":parent["tree"]["sha"],"tree":entries})
            if tree["sha"]!=git("write-tree").decode().strip():
                raise ValueError("tree mismatch")
        marker="Engineering evidence: "+evidence_sha256
        try:
            ref=self.api("GET","/git/ref/heads/"+branch)
        except urllib.error.HTTPError as exc:
            if exc.code!=404:
                raise
            new=self.api("POST","/git/commits",{"message":issue+" engineering proposal\n\n"+marker,"tree":tree["sha"],"parents":[commit]})
            ref=self.api("POST","/git/refs",{"ref":"refs/heads/"+branch,"sha":new["sha"]})
        head=ref["object"]["sha"]
        remote=self.api("GET","/git/commits/"+head)
        if remote["tree"]["sha"]!=tree["sha"] or [p["sha"] for p in remote["parents"]]!=[commit] or marker not in remote["message"]:
            raise ValueError("existing branch mismatch")
        from urllib.parse import urlencode
        prs=self.api("GET","/pulls?"+urlencode({"state":"all","head":REPO.split("/")[0]+":"+branch,"base":base}))
        if len(prs)>1:
            raise ValueError("ambiguous PR")
        pr=prs[0] if prs else self.api("POST","/pulls",{"title":issue+" engineering proposal","body":marker,"head":branch,"base":base,"draft":True})
        pr=self.api("GET","/pulls/"+str(pr["number"]))
        if pr["state"]!="open" or not pr["draft"] or pr["head"]["sha"]!=head or pr["head"]["repo"]["full_name"]!=REPO or pr["base"]["ref"]!=base or marker not in (pr["body"] or ""):
            raise ValueError("PR readback mismatch")
        return {"draft":True,"branch":branch,"evidence_sha256":evidence_sha256,"number":pr["number"],"head":head,"url":pr["html_url"]}

    def inspect(self,*,repository,number):
        if repository!=REPO or type(number) is not int or number<1:
            raise ValueError("invalid PR identity")
        pr=self.api("GET","/pulls/"+str(number))
        head=pr["head"]["sha"]
        checks=self.api("GET","/commits/"+head+"/check-runs?per_page=100")
        reviews=self.api("GET","/pulls/"+str(number)+"/reviews?per_page=100")
        protection=None
        try:
            protection=self.api("GET","/branches/main/protection")
        except urllib.error.HTTPError as exc:
            if exc.code not in (403,404):
                raise
        rules=None
        try:
            rules=self.api("GET","/rules/branches/main")
        except urllib.error.HTTPError as exc:
            if exc.code not in (403,404):
                raise
        # Only accept a narrow classic protection configuration; unknown rules fail closed.
        p=protection or {}
        required=p.get("required_status_checks") or {}
        review_policy=p.get("required_pull_request_reviews") or {}
        contexts=required.get("checks") or []
        protected=bool(contexts and required.get("strict") is True and
            (p.get("enforce_admins") or {}).get("enabled") is True and
            (p.get("required_conversation_resolution") or {}).get("enabled") is True and
            review_policy.get("dismiss_stale_reviews") is True and
            review_policy.get("required_approving_review_count",0)>=1 and rules==[])
        complete=checks.get("total_count")==len(checks.get("check_runs",[])) and len(reviews)<100
        def latest_check_passes(context):
            if type(context.get("app_id")) is not int:
                return False
            matches=[x for x in checks["check_runs"] if x.get("name")==context.get("context") and (x.get("app") or {}).get("id")==context["app_id"]]
            if not matches or any(type(x.get("id")) is not int for x in matches):
                return False
            latest_run=max(matches,key=lambda x:x["id"])
            return latest_run.get("status")=="completed" and latest_run.get("conclusion")=="success"
        passed=complete and bool(contexts) and all(latest_check_passes(c) for c in contexts)
        latest={}
        for v in sorted(reviews,key=lambda v:v.get("id",0)):
            if v["state"] in ("APPROVED","CHANGES_REQUESTED","DISMISSED"):
                latest[v["user"]["login"]]=v
        independent=complete and any(login in self.reviewers and login!=pr["user"]["login"] and
            v["state"]=="APPROVED" and v.get("commit_id")==head for login,v in latest.items()) and not any(
            v["state"]=="CHANGES_REQUESTED" for v in latest.values())
        # GitHub's protected merge operation enforces conversation resolution;
        # require a trusted exact-head acceptance record for local authorization.
        accepted=self.acceptance.get((number,head))=={"accepted":True,"threads_resolved":True}

        return {"head":head,"base":pr["base"]["ref"],"draft":pr["draft"],"state":pr["state"],
                "mergeable":pr["mergeable"] is True and pr["head"]["repo"]["full_name"]==REPO,
                "observed_protection":protection,"observed_rules":rules,
                "observed_checks":[{"name":c["name"],"status":c["status"],"conclusion":c["conclusion"]} for c in checks["check_runs"]],
                "observed_reviews":[{"login":v["user"]["login"],"state":v["state"],"commit":v.get("commit_id")} for v in reviews],
                "required_checks_passed":bool(passed),"independent_review_passed":bool(independent),
                "acceptance_passed":accepted,"no_blocking_threads":accepted and protected,"branch_protection_enforced":protected}

    def squash_merge(self,*,repository,number,expected_head):
        if repository!=REPO or type(number) is not int or number<1 or not re.fullmatch(r"[0-9a-f]{40}",expected_head):
            raise ValueError("invalid merge identity")
        state=self.inspect(repository=repository,number=number)
        if state["head"]!=expected_head or state["base"]!="main" or state["state"]!="open" or state["draft"]:
            raise ValueError("PR changed")
        if not all(state.get(k) is True for k in ("required_checks_passed","independent_review_passed","acceptance_passed","no_blocking_threads","branch_protection_enforced","mergeable")):
            raise ValueError("merge gate failed")
        return self.api("PUT","/pulls/"+str(number)+"/merge",{"sha":expected_head,"merge_method":"squash"})

