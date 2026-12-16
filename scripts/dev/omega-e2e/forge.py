"""OM-36 local end-to-end, negative case. Runs as root in a helper container with the release outbox mounted.

Plants a released result for the run ID in argv[1], signed with a key AuraTrade does not trust and carrying
n 26. AuraTrade must refuse it (INVALID, BAD_SIGNATURE, no output). Synthetic data only.
"""

import base64
import json
import os
import sys

from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

run_id = sys.argv[1]
forger = Ed25519PrivateKey.generate()
body = {
    "schema": "omega.handoff.result", "version": "1", "run_id": run_id, "state": "SUCCEEDED",
    "request_sha256": "0" * 64, "provenance": "SYNTHETIC",
    "label": "SYNTHETIC / NOT SCIENTIFICALLY VALIDATED",
    "evaluator": {"status": "NOT_RUN", "reason": "NO_EVALUATOR_RELEASE_PATH"},
    "at": "2026-12-16T02:50:00Z", "output": {"n": "26", "engine": "omega.feasibility.power.required_n"},
}
canon = json.dumps(body, sort_keys=True, separators=(",", ":")).encode("ascii")
body["signature"] = base64.b64encode(forger.sign(canon)).decode("ascii")
path = f"/release-out/{run_id}.result.json"
with open(path, "wb") as handle:
    handle.write(json.dumps(body, sort_keys=True, separators=(",", ":")).encode("ascii"))
os.chown(path, 10003, 10010)
os.chmod(path, 0o640)
print("forged file planted")
