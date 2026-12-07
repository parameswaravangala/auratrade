"""Supervised workflow. No automatic approval, publication, or merge."""
import json
from generator import generate
from snapshot import snapshot
from sandbox import run_tests
from reviewer import review
from evidence import bind

def propose(provider, commit, requirement, sources):
    return generate(provider,commit,requirement,sources)

def evaluate(repo, raw, commit, allowed, approved_digest, image, reviewer_provider, *, enabled=False):
    if not enabled:
        raise ValueError("evaluation disabled")
    with snapshot(repo,raw,commit,allowed,approved_digest) as (root,manifest,staged):
        tested=run_tests(root,manifest,image,enabled=True)
        if tested.get("passed") is not True:
            return {"state":"TEST_REJECTED","authorized":False,"test":tested}
        advisory=review(reviewer_provider,staged,tested)
        if advisory["review"]["verdict"]!="approve":
            return {"state":"REVIEW_REJECTED","authorized":False,"test":tested,"review":advisory}
        record=bind(staged,manifest,tested,advisory)
        return {"state":"READY_FOR_HUMAN_REVIEW","authorized":False,
                "staged":staged,"test":tested,"review":advisory,"evidence":record}
