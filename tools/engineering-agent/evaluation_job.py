"""Evaluation adapter for a trusted supervisor; queue payloads cannot grant approval."""
import json
import re
from orchestrator import evaluate

def execute_evaluation(repo, spec, approvals, image, reviewer, *, enabled=False):
    if not enabled or reviewer is None:
        raise ValueError("evaluation disabled")
    if not isinstance(spec,dict) or set(spec)!={"kind","commit","proposal","digest"} or spec["kind"]!="evaluate_proposal":
        raise ValueError("invalid evaluation job")
    digest=spec["digest"]
    if not isinstance(digest,str) or not re.fullmatch(r"[0-9a-f]{64}",digest):
        raise ValueError("invalid digest")
    approval=approvals.get(digest)
    if not isinstance(approval,dict) or set(approval)!={"commit","allowed"} or approval["commit"]!=spec["commit"]:
        raise ValueError("independent approval required")
    return evaluate(repo,json.dumps(spec["proposal"],sort_keys=True),spec["commit"],
                    approval["allowed"],digest,image,reviewer,enabled=True)
