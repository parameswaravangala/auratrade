import unittest
from unittest.mock import patch
from github_backend import GitHubBackend, REPO

class MergeInspectionTests(unittest.TestCase):
    def test_latest_check_controls_gate(self):
        head="a"*40
        backend=GitHubBackend(".", "test")
        checks=[{"id":1,"name":"build","app":{"id":7},"status":"completed","conclusion":"success"},
                {"id":2,"name":"build","app":{"id":7},"status":"completed","conclusion":"failure"}]
        pr={"head":{"sha":head,"repo":{"full_name":REPO}},"base":{"ref":"main"},"draft":False,"state":"open","mergeable":True,"user":{"login":"author"}}
        protection={"required_status_checks":{"strict":True,"checks":[{"context":"build","app_id":7}]},
                    "enforce_admins":{"enabled":True},"required_conversation_resolution":{"enabled":True},
                    "required_pull_request_reviews":{"dismiss_stale_reviews":True,"required_approving_review_count":1}}
        def api(method,path):
            if path=="/pulls/193": return pr
            if "/check-runs" in path: return {"total_count":len(checks),"check_runs":checks}
            if "/reviews?" in path: return []
            if path=="/branches/main/protection": return protection
            if path=="/rules/branches/main": return []
            raise AssertionError(path)
        with patch.object(backend,"api",side_effect=api):
            self.assertFalse(backend.inspect(repository=REPO,number=193)["required_checks_passed"])
            checks[1]["conclusion"]="success"
            self.assertTrue(backend.inspect(repository=REPO,number=193)["required_checks_passed"])
            checks[1]["status"]="in_progress"
            self.assertFalse(backend.inspect(repository=REPO,number=193)["required_checks_passed"])
