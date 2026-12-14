"""Shared guard for OM-27 research scripts: outputs must sit in git-ignored locations."""

import os
import subprocess


class GuardError(Exception):
    pass


def assert_git_ignored(path: str) -> None:
    """Refuse any output path that git would track (or that is outside a git work tree)."""
    absolute = os.path.abspath(path)
    try:
        result = subprocess.run(["git", "check-ignore", "-q", "--", absolute],
                                capture_output=True, text=True, check=False)
    except FileNotFoundError as exc:
        raise GuardError("git is required to verify that output is git-ignored") from exc
    if result.returncode != 0:
        raise GuardError(f"output path is not git-ignored, refusing to write: {absolute}")
