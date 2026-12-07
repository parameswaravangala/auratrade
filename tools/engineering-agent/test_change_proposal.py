import json
import unittest
from change_proposal import validate_change

class ChangeTests(unittest.TestCase):
    def setUp(self):
        self.sha="a"*40
        self.path="tools/engineering-agent/example.py"
        self.allowed={self.path:"b"*64}
        self.data={"commit":self.sha,"files":[{"path":self.path,"before_sha256":"b"*64,"content":"x = 1\n"}]}

    def check(self):
        return validate_change(json.dumps(self.data),self.sha,self.allowed)

    def test_inert(self):
        result=self.check()
        self.assertFalse(result["authorized"])
        self.assertEqual(result["state"],"CHANGE_PROPOSAL_ONLY")

    def test_path_escape(self):
        self.data["files"][0]["path"]="tools/engineering-agent/../example.py"
        with self.assertRaises(ValueError):
            self.check()

    def test_wrong_base(self):
        self.data["files"][0]["before_sha256"]="c"*64
        with self.assertRaises(ValueError):
            self.check()

    def test_invalid_python(self):
        self.data["files"][0]["content"]="def :"
        with self.assertRaises(SyntaxError):
            self.check()

    def test_duplicate_path(self):
        self.data["files"].append(dict(self.data["files"][0]))
        with self.assertRaises(ValueError):
            self.check()
