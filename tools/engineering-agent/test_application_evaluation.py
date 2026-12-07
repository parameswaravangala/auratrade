import hashlib
import json
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from change_proposal import validate_change
from application_evaluation import evaluate

class ApplicationEvaluationTests(unittest.TestCase):
    def setUp(self):
        temp=tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.repo=Path(temp.name)
        self.path="app/src/main/java/Example.java"
        original="class Example {}\n"
        source=self.repo/self.path
        source.parent.mkdir(parents=True)
        source.write_bytes(original.encode())
        self.git("init","-q")
        self.git("add",".")
        self.git("-c","user.name=Test","-c","user.email=test@example.invalid","commit","-qm","base")
        self.commit=self.git("rev-parse","HEAD").strip()
        self.allowed={self.path:hashlib.sha256(original.encode()).hexdigest()}
        self.changed="class Example { int value = 1; }\n"
        self.raw=json.dumps({"commit":self.commit,"files":[{"path":self.path,"before_sha256":self.allowed[self.path],"content":self.changed}]})
        self.approval=validate_change(self.raw,self.commit,self.allowed)["sha256"]
        self.image="sha256:"+"a"*64
        self.review_calls=0

    def git(self,*args):
        return subprocess.check_output(["git","-C",str(self.repo),*args]).decode()

    def propose(self,system,context):
        self.review_calls+=1
        return json.dumps({"record_sha256":json.loads(context)["record_sha256"],"verdict":"approve","findings":[]})

    def execute(self,passed=True,mismatch=False,approval=None):
        def build(root,profile,project,image,enabled=False):
            self.assertEqual((root/self.path).read_bytes(),self.changed.encode())
            manifest={self.path:hashlib.sha256(self.changed.encode()).hexdigest()}
            return {"state":"APPLICATION_BUILD_EXIT_ONLY","manifest":{} if mismatch else manifest,"image":image,"profile":profile,"passed":passed,"results":[{"exit_code":0 if passed else 1}]}
        with patch("application_evaluation.run",side_effect=build):
            return evaluate(self.repo,self.raw,self.commit,self.allowed,approval or self.approval,"java-maven","app",self.image,self,enabled=True)

    def test_success(self):
        result=self.execute()
        self.assertEqual(result["state"],"APPLICATION_ADVISORY_READY")
        self.assertFalse(result["authorized"])
        self.assertEqual(self.git("status","--porcelain"),"")

    def test_failed_build(self):
        self.assertEqual(self.execute(False)["state"],"APPLICATION_BUILD_REJECTED")
        self.assertEqual(self.review_calls,0)

    def test_mismatched_manifest(self):
        with self.assertRaises(ValueError):
            self.execute(mismatch=True)

    def test_wrong_approval(self):
        with self.assertRaises(ValueError):
            self.execute(approval="0"*64)

    def test_publish_exact_evaluated_patch(self):
        from application_publish import publish
        from publisher import REPO
        from unittest.mock import Mock
        result=self.execute()
        key=result["record_sha256"]
        approvals={key:{"issue":"AT-32","repository":REPO,"base":"main"}}
        backend=Mock()
        backend.ensure_draft.return_value={"draft":True,"branch":"engineering-agent/at-32-"+key[:20],"evidence_sha256":key}
        args=(backend,self.repo,self.raw,self.commit,self.allowed,self.approval,result,"AT-32")
        with self.assertRaises(ValueError):
            publish(*args,{},enabled=True)
        backend.ensure_draft.assert_not_called()
        response=publish(*args,approvals,enabled=True)
        self.assertEqual(response["state"],"DRAFT_REPORTED")
        self.assertIn("+"+self.changed,backend.ensure_draft.call_args.kwargs["patch"])
        self.assertEqual(self.git("status","--porcelain"),"")
        backend.reset_mock()
        result["build"]["manifest"]={}
        with self.assertRaises(ValueError):
            publish(*args,approvals,enabled=True)
        backend.ensure_draft.assert_not_called()
