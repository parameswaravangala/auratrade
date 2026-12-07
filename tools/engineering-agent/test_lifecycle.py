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
