"""Conflict resolution planning gate. Does not modify branches."""
import re

def resolution_plan(base, head, target, paths, attempt):
    if any(not isinstance(x,str) or not re.fullmatch(r"[0-9a-f]{40}",x) for x in (base,head,target)):
        raise ValueError("pinned commits required")
    if type(attempt) is not int or attempt<1:
        raise ValueError("invalid attempt")
    if not isinstance(paths,list) or not paths or any(not isinstance(p,str) or not p or p.startswith("/") or ".." in p.split("/") or "\\" in p or any(ord(c)<32 for c in p) for p in paths):
        raise ValueError("invalid conflict paths")
    sensitive=(".github/","infra/","security/","tools/engineering-agent/")
    if attempt>3 or len(paths)>10 or any(p.startswith(sensitive) or p.lower().endswith((".lock",".sql",".pem",".key")) or "migration" in p.lower() for p in paths):
        return {"state":"ESCALATE","authorized":False}
    return {"state":"RESOLUTION_PROPOSAL_REQUIRED","authorized":False,
            "merge_base":base,"head":head,"target":target,"paths":sorted(set(paths)),
            "required":["three_way_intent_analysis","isolated_resolution","preserve_both_intents",
                        "fresh_tests","independent_review","new_head_approval","required_ci"],
            "reuse_prior_approval":False}
