import json
import subprocess
import tempfile
import unittest
from pathlib import Path
from queue_runtime import Queue
from worker import inspect_repo, run_once

class WorkerTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        root = Path(self.temp.name)
        self.repo = root / "repo"
        self.repo.mkdir()
        self.db = root / "queue.db"
        def git(*args):
            return subprocess.check_output(["git", "-C", str(self.repo), *args]).decode().strip()
        git("init", "-q")
        (self.repo / "demo.py").write_text("pass")
        git("add", "demo.py")
        git("-c", "user.email=test@example.invalid", "-c", "user.name=Test", "commit", "-qm", "fixture")
        self.sha = git("rev-parse", "HEAD")
        self.q = Queue(self.db)
        self.addCleanup(self.q.close)

    def test_claim_execute_persist(self):
        self.q.enqueue("inspect", json.dumps({"kind":"repo_inspect","commit":self.sha}))
        self.assertTrue(run_once(self.db, self.repo))
        row = self.q.status()[0]
        self.assertEqual(row["status"], "done")
        self.assertEqual(json.loads(row["evidence"])["tracked_files"], 1)
        self.assertEqual(json.loads(row["evidence"])["commit"], self.sha)
        self.assertFalse(run_once(self.db, self.repo))

    def test_reject_unknown_task(self):
        self.q.enqueue("bad", json.dumps({"kind":"shell","command":"echo nope"}), max_attempts=1)
        self.assertTrue(run_once(self.db, self.repo))
        self.assertEqual(self.q.status()[0]["status"], "dead")

    def test_planning_worker_persists_inert_proposal(self):
        sha = self.sha
        class Fake:
            def propose(self, system, context):
                self_context = json.loads(context)
                assert self_context["commit"] == sha
                return json.dumps({"issue":"AT-32","commit":sha,"decision":"propose",
                    "rationale":"Review inventory","steps":[{"role":"qa","action":"Inspect tests","acceptance":"Record evidence"}]})
        self.q.enqueue("plan", json.dumps({"kind":"engineering_plan","issue":"AT-32",
                       "commit":sha,"requirement":"Review coverage"}))
        self.assertTrue(run_once(self.db,self.repo,provider=Fake()))
        row = self.q.status()[0]
        self.assertEqual(row["status"],"done")
        evidence = json.loads(row["evidence"])
        self.assertEqual(evidence["state"],"PROPOSAL_ONLY")
        self.assertFalse(evidence["authorized"])

    def test_planning_disabled_by_default(self):
        self.q.enqueue("plan", json.dumps({"kind":"engineering_plan","issue":"AT-32",
                       "commit":self.sha,"requirement":"Review coverage"}),max_attempts=1)
        self.assertTrue(run_once(self.db,self.repo))
        self.assertEqual(self.q.status()[0]["status"],"dead")

    def test_require_pinned_commit(self):
        with self.assertRaises(ValueError):
            inspect_repo(self.repo, {"kind":"repo_inspect","commit":"HEAD"})

if __name__ == "__main__":
    unittest.main()
