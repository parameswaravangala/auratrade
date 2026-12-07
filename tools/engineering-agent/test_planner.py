import json
import unittest
from planner import PlanningInput, plan, validate

class Fake:
    def __init__(self, response):
        self.response = response
    def propose(self, system, context):
        assert "untrusted" in system
        assert json.loads(context)["issue"] == "AT-32"
        return self.response

class PlannerTests(unittest.TestCase):
    def setUp(self):
        self.request = PlanningInput("AT-32","a"*40,"Audit requirements","Pinned tree")
        self.data = {"issue":"AT-32","commit":"a"*40,"decision":"propose",
                     "rationale":"Inspect evidence","steps":[{"role":"qa","action":"Compare tests","acceptance":"Record evidence"}]}

    def test_proposal_is_inert_and_deterministic(self):
        first = plan(Fake(json.dumps(self.data)),self.request)
        second = plan(Fake(json.dumps(self.data,sort_keys=True)),self.request)
        self.assertEqual(first,second)
        self.assertFalse(first["authorized"])
        self.assertEqual(first["state"],"PROPOSAL_ONLY")

    def test_abstention(self):
        self.data.update(decision="abstain",steps=[])
        self.assertEqual(validate(json.dumps(self.data),self.request)["decision"],"abstain")

    def test_wrong_commit_and_unknown_fields(self):
        self.data["commit"]="b"*40
        with self.assertRaises(ValueError):
            validate(json.dumps(self.data),self.request)
        self.data["commit"]="a"*40
        self.data["execute"]=True
        with self.assertRaises(ValueError):
            validate(json.dumps(self.data),self.request)

    def test_duplicate_keys_and_invalid_role(self):
        with self.assertRaises(ValueError):
            validate('{"issue":"AT-32","issue":"AT-33"}',self.request)
        self.data["steps"][0]["role"]="root"
        with self.assertRaises(ValueError):
            validate(json.dumps(self.data),self.request)

    def test_context_bound(self):
        with self.assertRaises(ValueError):
            PlanningInput("AT-32","a"*40,"x"*30000,"").serialize()

    def test_repository_evidence_gate(self):
        path=".github/workflows/ci.yml"
        request=PlanningInput("AT-32","a"*40,"Audit validation",json.dumps({"excerpts":[{"path":path,"excerpt":"name: CI"}]}))
        with self.assertRaisesRegex(ValueError,"rationale lacks"):
            plan(Fake(json.dumps(self.data)),request)
        self.data["rationale"]="Existing CI is declared in "+path
        with self.assertRaisesRegex(ValueError,"step lacks"):
            plan(Fake(json.dumps(self.data)),request)
        self.data["steps"][0]["action"]="Inspect "+path
        self.assertEqual(plan(Fake(json.dumps(self.data)),request)["state"],"PROPOSAL_ONLY")
        self.data.update(decision="abstain",steps=[],rationale="Insufficient evidence")
        self.assertEqual(plan(Fake(json.dumps(self.data)),request)["plan"]["decision"],"abstain")

if __name__ == "__main__":
    unittest.main()
