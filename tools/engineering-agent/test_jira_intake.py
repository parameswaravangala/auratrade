import json
import tempfile
import unittest
from pathlib import Path
from queue_runtime import Queue
from jira_intake import intake

class IntakeTests(unittest.TestCase):
    def setUp(self):
        t = tempfile.TemporaryDirectory()
        self.addCleanup(t.cleanup)
        self.q = Queue(Path(t.name) / "queue.db")
        self.addCleanup(self.q.close)
        self.sha = "a" * 40

    def issue(self, key, category="new", labels=None, priority="High"):
        return {"key":key,"fields":{"status":{"statusCategory":{"key":category}},
                 "labels":["engineering-agent-readonly"] if labels is None else labels,
                 "priority":{"name":priority}}}

    def test_intake_is_idempotent(self):
        auth = {"AT-32":self.sha}
        self.assertEqual(intake(self.q,auth,self.issue)["enqueued"],["AT-32"])
        self.assertEqual(intake(self.q,auth,self.issue)["existing"],["AT-32"])
        job = self.q.claim()
        self.assertEqual(job["priority"],80)
        self.assertEqual(json.loads(job["description"]),{"kind":"repo_inspect","commit":self.sha})

    def test_label_and_status_gate(self):
        self.assertEqual(intake(self.q,{"AT-32":self.sha},lambda k:self.issue(k,labels=[]))["ineligible"],["AT-32"])
        self.assertEqual(intake(self.q,{"AT-32":self.sha},lambda k:self.issue(k,category="done"))["ineligible"],["AT-32"])
        self.assertEqual(self.q.status(),[])

    def test_malformed_response_and_invalid_authorization(self):
        self.assertEqual(intake(self.q,{"AT-32":self.sha},lambda k:{})["failed"][0]["key"],"AT-32")
        with self.assertRaises(ValueError):
            intake(self.q,{"OTHER-1":self.sha},self.issue)
        self.assertEqual(self.q.status(),[])

if __name__ == "__main__":
    unittest.main()
