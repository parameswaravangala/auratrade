import hashlib
import json
import subprocess
import tempfile
import unittest
from pathlib import Path
from change_proposal import validate_change
from stage_change import stage

class StageTests(unittest.TestCase):
    def setUp(self):
        t=tempfile.TemporaryDirectory()
        self.addCleanup(t.cleanup)
        self.repo=Path(t.name)
        self.path="tools/engineering-agent/example.py"
        self.file=self.repo/self.path
        self.file.parent.mkdir(parents=True)
        self.file.write_bytes(b"x = 1\n")
        self.git("init","-q")
        self.git("add",".")
        self.git("-c","user.name=Test","-c","user.email=test@example.invalid","commit","-qm","base")
        self.sha=self.git("rev-parse","HEAD").strip()
        self.allowed={self.path:hashlib.sha256(b"x = 1\n").hexdigest()}
        self.raw=json.dumps({"commit":self.sha,"files":[{"path":self.path,"before_sha256":self.allowed[self.path],"content":"x = 2\n"}]})
        self.digest=validate_change(self.raw,self.sha,self.allowed)["sha256"]

    def git(self,*args):
        return subprocess.check_output(["git","-C",str(self.repo),*args]).decode()

    def test_review_only(self):
        result=stage(self.repo,self.raw,self.sha,self.allowed,self.digest)
        self.assertIn("+x = 2",result["patch"])
        self.assertFalse(result["applied"])
        self.assertEqual(self.file.read_bytes(),b"x = 1\n")
        self.assertEqual(self.git("status","--porcelain"),"")

    def test_wrong_approval(self):
        with self.assertRaises(ValueError):
            stage(self.repo,self.raw,self.sha,self.allowed,"0"*64)

    def test_wrong_blob(self):
        allowed={self.path:"0"*64}
        raw=json.dumps({"commit":self.sha,"files":[{"path":self.path,"before_sha256":"0"*64,"content":"x = 2\n"}]})
        digest=validate_change(raw,self.sha,allowed)["sha256"]
        with self.assertRaises(ValueError):
            stage(self.repo,raw,self.sha,allowed,digest)
