"""Reconcile completed queue stages; deterministic IDs permit restart recovery."""
import json
from evidence import digest
from queue_runtime import Queue

def reconcile(db,evaluation,publication,planning=None):
    if evaluation is None and planning is None:
        return 0
    q=Queue(db)
    count=0
    try:
        for row in q.status():
            if row["status"]!="done" or not row["evidence"]:
                continue
            spec=json.loads(row["description"])
            result=json.loads(row["evidence"])
            if spec.get("kind")=="engineering_plan" and result.get("state")=="PROPOSAL_ONLY" and planning is not None:
                plan=result["plan"]
                entry=planning.get(spec["issue"])
                if not isinstance(entry,dict) or entry.get("commit")!=spec["commit"] or entry.get("requirement")!=spec["requirement"] or plan.get("decision")!="propose" or plan.get("issue")!=spec["issue"] or plan.get("commit")!=spec["commit"]:
                    continue
                next_spec={"kind":"code_proposal","commit":spec["commit"],"requirement":spec["requirement"]+"\nAdvisory plan: "+json.dumps(plan,sort_keys=True),"paths":entry["paths"]}
            elif evaluation is not None and spec.get("kind")=="code_proposal" and result.get("state")=="CHANGE_PROPOSAL_ONLY":
                key=result["sha256"]
                approval=evaluation["approvals"].get(key)
                if not isinstance(approval,dict) or approval.get("commit")!=spec["commit"] or not {"profile","root","image","allowed"}<=approval.keys():
                    continue
                next_spec={"kind":"evaluate_application","commit":spec["commit"],"proposal":json.dumps(result["proposal"],sort_keys=True),"digest":key}
            elif spec.get("kind")=="evaluate_application" and result.get("state")=="APPLICATION_ADVISORY_READY" and publication is not None:
                approval=publication["approvals"].get(result["record_sha256"])
                if not isinstance(approval,dict) or not isinstance(approval.get("issue"),str):
                    continue
                next_spec={"kind":"publish_application","commit":spec["commit"],"proposal":spec["proposal"],"digest":spec["digest"],"result":result,"issue":approval["issue"]}
            else:
                continue
            jid="transition:"+digest({"parent":row["id"],"spec":next_spec})
            count+=int(q.enqueue(jid,json.dumps(next_spec,sort_keys=True),priority=10))
        return count
    finally:
        q.close()
