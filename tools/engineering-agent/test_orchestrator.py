import hashlib
import json
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from generator import generate
from orchestrator import evaluate
from reviewer import CRITERIA

class FlowTests(unittest.TestCase):
    def setUp(self):
        t=tempfile.TemporaryDirectory()
        self.addCleanup(t.cleanup)
        self.repo=Path(t.name)
        self.path="tools/engineering-agent/example.py"
        self.original="x = 1\n"
        file=self.repo/self.path
        file.parent.mkdir(parents=True)
        file.write_bytes(self.original.encode())
        (file.parent/"test_example.py").write_bytes(b"import unittest\n")
        self.git("init","-q")
        self.git("add",".")
        self.git("-c","user.name=Test","-c","user.email=test@example.invalid","commit","-qm","base")
        self.commit=self.git("rev-parse","HEAD").strip()
        self.allowed={self.path:hashlib.sha256(self.original.encode()).hexdigest()}
        class Generator:
            def propose(inner,system,context):
                return json.dumps({"commit":self.commit,"files":[{"path":self.path,"before_sha256":self.allowed[self.path],"content":"x = 2\n"}]})
        proposal=generate(Generator(),self.commit,"Change example",{self.path:self.original})
        self.raw=json.dumps(proposal["proposal"])
        self.approval=proposal["sha256"]

    def git(self,*args):
        return subprocess.check_output(["git","-C",str(self.repo),*args]).decode()

    def propose(self,system,context):
        data=json.loads(context)
        return json.dumps({"patch_sha256":data["patch_sha256"],"verdict":"approve","checks":dict.fromkeys(CRITERIA,"pass"),"findings":[]})

    def execute(self,passed=True):
        def fake(root,manifest,image,enabled=False):
            self.assertEqual((root/"example.py").read_bytes(),b"x = 2\n")
            self.assertEqual(manifest["example.py"],hashlib.sha256(b"x = 2\n").hexdigest())
            return {"state":"TEST_EXIT_ONLY","passed":passed,"exit_code":0 if passed else 1,"snapshot":manifest,"image":image}
        with patch("orchestrator.run_tests",side_effect=fake):
            return evaluate(self.repo,self.raw,self.commit,self.allowed,self.approval,"sha256:"+"a"*64,self,enabled=True)

    def test_success(self):
        result=self.execute()
        self.assertEqual(result["state"],"READY_FOR_HUMAN_REVIEW")
        self.assertFalse(result["authorized"])
        self.assertEqual(self.git("status","--porcelain"),"")

    def test_failure(self):
        self.assertEqual(self.execute(False)["state"],"TEST_REJECTED")

    def test_default_deny(self):
        with self.assertRaises(ValueError):
            evaluate(self.repo,self.raw,self.commit,self.allowed,self.approval,"sha256:"+"a"*64,self)
