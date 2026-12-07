import json
import tempfile
import unittest
from pathlib import Path
from queue_runtime import Queue
from lifecycle import reconcile

class LifecycleTests(unittest.TestCase):
    def test_restart_and_authorization(self):
        with tempfile.TemporaryDirectory() as tmp:
            db=Path(tmp)/"queue.db"
            commit="a"*40
            key="b"*64
            record="c"*64
            q=Queue(db)
            q.enqueue("proposal",json.dumps({"kind":"code_proposal","commit":commit}))
            job=q.claim()
            q.finish(job["id"],job["lease_token"],evidence=json.dumps({"state":"CHANGE_PROPOSAL_ONLY","sha256":key,"proposal":{"commit":commit,"files":[]}}))
            q.close()
            evaluation={"approvals":{}}
            self.assertEqual(reconcile(db,evaluation,None),0)
            evaluation["approvals"][key]={"commit":commit,"allowed":{},"profile":"java-maven","root":"app","image":"sha256:"+"d"*64}
            self.assertEqual(reconcile(db,evaluation,None),1)
            self.assertEqual(reconcile(db,evaluation,None),0)
            q=Queue(db)
            job=q.claim()
            self.assertEqual(json.loads(job["description"])["kind"],"evaluate_application")
            q.finish(job["id"],job["lease_token"],evidence=json.dumps({"state":"APPLICATION_ADVISORY_READY","record_sha256":record}))
            q.close()
            publication={"approvals":{}}
            self.assertEqual(reconcile(db,evaluation,publication),0)
            publication["approvals"][record]={"issue":"AT-32"}
            self.assertEqual(reconcile(db,evaluation,publication),1)
            self.assertEqual(reconcile(db,evaluation,publication),0)
            q=Queue(db)
            try:
                self.assertEqual(len(q.status()),3)
                job=q.claim()
                self.assertEqual(json.loads(job["description"])["kind"],"publish_application")
            finally:
                q.close()

    def test_jira_to_planning_to_generation(self):
        from jira_intake import intake
        with tempfile.TemporaryDirectory() as tmp:
            db=Path(tmp)/"queue.db"
            commit="a"*40
            authorized={"AT-32":{"commit":commit,"requirement":"Improve validation","paths":["ui/src/api/client.test.ts"]}}
            def fetch(key):
                return {"key":key,"fields":{"status":{"statusCategory":{"key":"new"}},"labels":["engineering-agent-planning"],"priority":{"name":"High"}}}
            q=Queue(db)
            try:
                self.assertEqual(intake(q,authorized,fetch)["enqueued"],["AT-32"])
                self.assertEqual(intake(q,authorized,fetch)["existing"],["AT-32"])
                job=q.claim()
                self.assertEqual(json.loads(job["description"])["kind"],"engineering_plan")
                q.finish(job["id"],job["lease_token"],evidence=json.dumps({"state":"PROPOSAL_ONLY","plan":{"issue":"AT-32","commit":commit,"decision":"propose","steps":[]}}))
            finally:
                q.close()
            self.assertEqual(reconcile(db,None,None,{}),0)
            self.assertEqual(reconcile(db,None,None,authorized),1)
            self.assertEqual(reconcile(db,None,None,authorized),0)
            q=Queue(db)
            try:
                spec=json.loads(q.claim()["description"])
                self.assertEqual(spec["kind"],"code_proposal")
                self.assertEqual(spec["paths"],authorized["AT-32"]["paths"])
            finally:
                q.close()
