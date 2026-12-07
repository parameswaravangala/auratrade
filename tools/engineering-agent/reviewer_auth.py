"""GitHub App authentication; never print tokens or private key material."""
import json
import os
import time
import urllib.request
from pathlib import Path
from github_backend import NoRedirect, REPO

def installation_token():
    import jwt
    app=os.environ["AURA_REVIEWER_APP_ID"]
    installation=os.environ["AURA_REVIEWER_INSTALLATION_ID"]
    if not app.isascii() or not app.isdecimal() or not installation.isascii() or not installation.isdecimal():
        raise ValueError("invalid app identifiers")
    key=Path(os.environ["AURA_REVIEWER_KEY_PATH"]).resolve()
    if key.stat().st_size>32768:
        raise ValueError("invalid key size")
    now=int(time.time())
    signed=jwt.encode({"iat":now-60,"exp":now+480,"iss":app},key.read_bytes(),algorithm="RS256")
    opener=urllib.request.build_opener(NoRedirect(),urllib.request.ProxyHandler({}))
    def request(path,token,body=None):
        req=urllib.request.Request("https://api.github.com"+path,
            data=None if body is None else json.dumps(body).encode(),
            headers={"Authorization":"Bearer "+token,"Accept":"application/vnd.github+json",
                     "Content-Type":"application/json","X-GitHub-Api-Version":"2022-11-28"})
        with opener.open(req,timeout=30) as response:
            raw=response.read(1048577)
        if len(raw)>1048576:
            raise ValueError("response too large")
        return json.loads(raw)
    identity=request("/app",signed)
    if str(identity["id"])!=app:
        raise ValueError("app identity mismatch")
    installed=request("/app/installations/"+installation,signed)
    if str(installed["app_id"])!=app or installed["account"]["login"].lower()!=REPO.split("/")[0].lower():
        raise ValueError("installation identity mismatch")
    result=request("/app/installations/"+installation+"/access_tokens",signed,
        {"repositories":[REPO.split("/")[1]],"permissions":{"contents":"read","pull_requests":"write","checks":"read"}})
    permissions=result["permissions"]
    if permissions.get("contents")!="read" or permissions.get("pull_requests")!="write" or permissions.get("checks")!="read" or any(v=="write" and k!="pull_requests" for k,v in permissions.items()):
        raise ValueError("unexpected token permissions")
    repos=request("/installation/repositories",result["token"])
    if repos["total_count"]!=1 or [x["full_name"].lower() for x in repos["repositories"]]!=[REPO.lower()]:
        raise ValueError("repository scope mismatch")
    return result["token"],{"app":identity["slug"],"reviewer_login":identity["slug"]+"[bot]","repository":REPO,"permissions":permissions,"expires_at":result["expires_at"]}

if __name__=="__main__":
    from github_backend import GitHubBackend
    token,metadata=installation_token()
    pr=GitHubBackend("../..",token).api("GET","/pulls/193")
    print(json.dumps({"status":"PASS","scope":"authentication and PR read only",**metadata,"pr":pr["number"],"head":pr["head"]["sha"],"distinct_from_author":metadata["reviewer_login"].lower()!=pr["user"]["login"].lower()},indent=2))
