import tempfile
import unittest
from pathlib import Path
from queue_runtime import Queue

class QueueTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.path = Path(self.tmp.name) / "agent.db"
        self.q = Queue(self.path)
        self.addCleanup(self.tmp.cleanup)
        self.addCleanup(self.q.close)

    def test_priority_and_exclusive_claim(self):
        self.q.enqueue("low","Low",1,now=1)
        self.q.enqueue("high","High",2,now=1)
        other = Queue(self.path)
        self.addCleanup(other.close)
        self.assertEqual(self.q.claim(now=2)["id"],"high")
        self.assertEqual(other.claim(now=2)["id"],"low")
        self.assertIsNone(other.claim(now=2))

    def test_reopen_and_expired_lease(self):
        self.q.enqueue("A","Audit",now=1)
        old = self.q.claim(lease_seconds=5,now=2)
        other = Queue(self.path)
        self.addCleanup(other.close)
        new = other.claim(now=7)
        self.assertEqual(new["attempts"],2)
        with self.assertRaises(ValueError):
            self.q.finish("A",old["lease_token"],evidence="stale",now=8)
        other.finish("A",new["lease_token"],evidence="verified commit abc",now=8)
        self.assertEqual(self.q.status()[0]["status"],"done")

    def test_retry_and_dead_letter(self):
        self.q.enqueue("A","Audit",max_attempts=2,now=1)
        first = self.q.claim(now=2)
        self.q.finish("A",first["lease_token"],error="failed",now=3)
        self.assertIsNone(self.q.claim(now=32))
        second = self.q.claim(now=33)
        self.q.finish("A",second["lease_token"],error="failed again",now=34)
        self.assertEqual(self.q.status()[0]["status"],"dead")
        self.assertIsNone(self.q.claim(now=1000))

    def test_duplicate_and_evidence(self):
        self.assertTrue(self.q.enqueue("A","Audit",now=1))
        self.assertFalse(self.q.enqueue("A","Audit",now=2))
        with self.assertRaises(ValueError):
            self.q.enqueue("A","Different",now=2)
        a = self.q.claim(now=3)
        with self.assertRaises(ValueError):
            self.q.finish("A",a["lease_token"],evidence=" ",now=4)
        self.q.heartbeat("A",a["lease_token"],lease_seconds=400,now=4)
        self.assertIsNone(self.q.claim(now=350))
        self.q.finish("A",a["lease_token"],evidence="test receipt",now=351)
        self.assertEqual(self.q.status()[0]["evidence"],"test receipt")

if __name__ == "__main__":
    unittest.main()
