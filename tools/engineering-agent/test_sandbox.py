import hashlib
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch, Mock
from sandbox import run_tests

class SandboxTests(unittest.TestCase):
    def setUp(self):
        t=tempfile.TemporaryDirectory()
        self.addCleanup(t.cleanup)
        self.root=Path(t.name)
        data=b"x = 1\n"
        (self.root/"example.py").write_bytes(data)
        self.hashes={"example.py":hashlib.sha256(data).hexdigest()}
        self.image="sha256:"+"a"*64

    def test_default_deny(self):
        with self.assertRaises(ValueError):
            run_tests(self.root,self.hashes,self.image)

    def test_hash_mismatch(self):
        with self.assertRaises(ValueError):
            run_tests(self.root,{"example.py":"0"*64},self.image,enabled=True)

    @patch("sandbox.subprocess.run")
    def test_isolation_and_cleanup(self, run):
        run.return_value=Mock(returncode=0)
        result=run_tests(self.root,self.hashes,self.image,enabled=True)
        command=run.call_args_list[0].args[0]
        for flag in ("--network=none","--read-only","--cap-drop=ALL","--pull=never","--user=65534:65534"):
            self.assertIn(flag,command)
        self.assertEqual(run.call_args_list[1].args[0][:3],["docker","rm","-f"])
        self.assertTrue(result["passed"])
        self.assertEqual(result["state"],"TEST_EXIT_ONLY")
