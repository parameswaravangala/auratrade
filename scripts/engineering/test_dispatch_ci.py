import unittest
from dispatch_ci import dispatch, event_key, marker, result

REPO = "owner/repo"
SHA = "a" * 40


def run(number, conclusion="success", status="completed", attempt=1):
    return {
        "id": number, "run_attempt": attempt, "status": status,
        "conclusion": conclusion, "head_sha": SHA, "head_branch": "feature",
        "head_repository": {"full_name": REPO}, "event": "pull_request",
    }


class FakeGitHub:
    repository = REPO

    def __init__(self):
        self.pr = {
            "state": "open", "head": {"sha": SHA, "ref": "feature", "repo": {"full_name": REPO}},
            "base": {"repo": {"full_name": REPO}},
            "labels": [{"name": "engineering-queue"}],
        }
        self.ci = [run(10)]
        self.browser = [run(11)]
        self.comments = []
        self.posted = []
        self.reads = 0
        self.change_head = False

    def request(self, path, body=None):
        if body is not None:
            self.posted.append(body)
            self.comments.append({"user": {"login": "github-actions[bot]"}, **body})
            return {}
        self.reads += 1
        if self.change_head and self.reads > 1:
            return {**self.pr, "head": {**self.pr["head"], "sha": "b" * 40}}
        return self.pr

    def pages(self, path, key=None):
        if "/actions/workflows/ci.yml/" in path:
            return iter(self.ci)
        if "/actions/workflows/browser-e2e.yml/" in path:
            return iter(self.browser)
        if path.endswith("/comments"):
            return iter(self.comments)
        raise AssertionError(path)


class DispatcherTest(unittest.TestCase):
    def test_waits_for_both_workflows(self):
        api = FakeGitHub()
        api.browser = [run(11, None, "in_progress")]
        self.assertEqual(dispatch(api, 196, SHA), "WAITING_REQUIRED_CI")
        self.assertFalse(api.posted)

    def test_success_and_duplicate(self):
        api = FakeGitHub()
        self.assertEqual(dispatch(api, 196, SHA), "CI_SUCCESS")
        self.assertEqual(dispatch(api, 196, SHA), "SKIP_DUPLICATE")
        self.assertEqual(len(api.posted), 1)
        self.assertIn("AURA_ENGINEERING_CI_COMPLETED", api.posted[0]["body"])

    def test_failed_and_cancelled_outcomes(self):
        api = FakeGitHub()
        api.ci = [run(10, "failure")]
        self.assertEqual(dispatch(api, 196, SHA), "CI_FAILURE")
        api.ci = [run(10, "cancelled", attempt=2)]
        self.assertEqual(dispatch(api, 196, SHA), "CI_INCONCLUSIVE")
        self.assertEqual(len(api.posted), 2)

    def test_latest_run_attempt_not_old_success(self):
        api = FakeGitHub()
        api.ci = [run(10), run(12, None, "queued")]
        self.assertEqual(dispatch(api, 196, SHA), "WAITING_REQUIRED_CI")

    def test_unlabelled_fork_closed_and_stale_are_skipped(self):
        for field, value in (
            ("labels", []),
            ("state", "closed"),
            ("head", {"sha": SHA, "repo": {"full_name": "fork/repo"}}),
            ("head", {"sha": "b" * 40, "repo": {"full_name": REPO}}),
        ):
            api = FakeGitHub()
            api.pr[field] = value
            self.assertEqual(dispatch(api, 196, SHA), "SKIP_NOT_ELIGIBLE")
            self.assertFalse(api.posted)

    def test_rechecks_head_before_publish(self):
        api = FakeGitHub()
        api.change_head = True
        self.assertEqual(dispatch(api, 196, SHA), "SKIP_STALE_HEAD")
        self.assertFalse(api.posted)

    def test_user_cannot_fake_dedup_marker(self):
        api = FakeGitHub()
        key = event_key(REPO, 196, SHA, [api.ci[0], api.browser[0]])
        api.comments = [{"user": {"login": "other"}, "body": marker(key)}]
        self.assertEqual(dispatch(api, 196, SHA), "CI_SUCCESS")

    def test_dry_run_never_writes(self):
        api = FakeGitHub()
        self.assertEqual(dispatch(api, 196, SHA, True), "DRY_RUN_CI_SUCCESS")
        self.assertFalse(api.posted)

    def test_missing_workflow_and_foreign_run(self):
        api = FakeGitHub()
        api.browser = []
        self.assertEqual(dispatch(api, 196, SHA), "WAITING_REQUIRED_CI")
        api.browser = [{**run(11), "head_repository": {"full_name": "fork/repo"}}]
        self.assertEqual(dispatch(api, 196, SHA), "WAITING_REQUIRED_CI")
        self.assertIsNone(result([]))


if __name__ == "__main__":
    unittest.main()
