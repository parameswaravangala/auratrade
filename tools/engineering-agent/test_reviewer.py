import hashlib
import json
import unittest
from reviewer import review, CRITERIA

class ReviewTests(unittest.TestCase):
    def setUp(self):
        patch="+x = 2\n"
        digest=hashlib.sha256(patch.encode()).hexdigest()
        self.staged={"state":"REVIEW_ONLY","applied":False,"patch":patch,"patch_sha256":digest}
        self.evidence={"state":"TEST_EXIT_ONLY","passed":True,"exit_code":0}
        self.response={"patch_sha256":digest,"verdict":"approve","checks":dict.fromkeys(CRITERIA,"pass"),"findings":[]}

    def propose(self,system,context):
        return json.dumps(self.response)

    def test_advisory(self):
        self.assertFalse(review(self,self.staged,self.evidence)["authorized"])

    def test_failed_check(self):
        self.response["checks"]["security"]="fail"
        with self.assertRaises(ValueError):
            review(self,self.staged,self.evidence)

    def test_failed_tests(self):
        self.evidence["passed"]=False
        with self.assertRaises(ValueError):
            review(self,self.staged,self.evidence)

    def test_patch_mismatch(self):
        self.staged["patch"]="different"
        with self.assertRaises(ValueError):
            review(self,self.staged,self.evidence)
